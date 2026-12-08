package org.example.utils;

/**
 * ESPN's playoff seeding for leagues without divisions: win percentage, then
 * ties are broken one seed at a time.
 *
 * For teams tied on win percentage, the next seed goes to:
 * <ol>
 * <li>the team with the best head-to-head record among the remaining tied
 * teams, but only if every pair of them played each other the same number of
 * times; otherwise this step is skipped;</li>
 * <li>failing a single best team, the team with the most total points for.</li>
 * </ol>
 * After each seed is given out, the process starts again at step 1 with the
 * teams still tied. When head-to-head leaves two or more teams level at the
 * top, points for is compared among just those teams.
 *
 * Final points totals are unknown while games remain, so every way a
 * points-for step can go is followed, as long as it fits the totals that can
 * no longer change (a team with no games left can't pass a team ahead of it).
 * A team that is in on some of those and out on others is "points-dependent".
 * ESPN's later steps (division record, points against, coin flip) only matter
 * for exactly equal points and are not modelled.
 *
 * Not thread-safe: each thread needs its own instance (it reuses scratch arrays).
 */
public final class TieBreaker {
    /** Makes the playoffs no matter how points tiebreakers go. */
    public static final int IN = 0;
    /** Playoff fate depends on a total-points tiebreaker. */
    public static final int POINTS = 1;
    /** Misses the playoffs no matter how points tiebreakers go. */
    public static final int OUT = 2;

    private static final int SEEN_IN = 1 << IN;
    private static final int SEEN_OUT = 1 << OUT;

    private final int n;
    private final int spots;
    private final int[][] meetings;
    private final int[][] gameTies;
    /** lockedAbove[i] = teams that finish ahead of i on points whatever happens. */
    private final long[] lockedAbove;

    // Scratch space reused on every call.
    private final int[] order;
    private final long[] num;
    private final long[] den;
    private final int[] seen;
    private final long[] rivals;
    /** above[d][i] = teams placed ahead of i on points, at search depth d. */
    private final long[][] above;
    private int[][] h2h;
    private long tier;

    /**
     * @param spots           number of playoff spots
     * @param pointsFor       current total points for, by team index
     * @param pointsCanChange whether each team still has games left (so its
     *                        points total can still go up)
     * @param meetings        meetings[i][j] = regular-season games between i
     *                        and j, played and still to play
     * @param gameTies        gameTies[i][j] = played games between i and j
     *                        that ended level
     */
    public TieBreaker(int spots, double[] pointsFor, boolean[] pointsCanChange,
            int[][] meetings, int[][] gameTies) {
        this.n = pointsFor.length;
        if (n > 64) {
            throw new IllegalArgumentException("At most 64 teams");
        }
        this.spots = spots;
        this.meetings = meetings;
        this.gameTies = gameTies;
        this.lockedAbove = new long[n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                // Points only go up, so a lead is locked once the trailing team has no games left.
                if (pointsFor[j] > pointsFor[i] && !pointsCanChange[i]) {
                    lockedAbove[i] |= 1L << j;
                }
            }
        }
        this.order = new int[n];
        this.num = new long[n];
        this.den = new long[n];
        this.seen = new int[n];
        this.rivals = new long[n];
        this.above = new long[n + 1][n];
    }

    /**
     * Classify every team as IN, POINTS or OUT for one final set of records.
     *
     * @param h2h       h2h[i][j] = wins by team i over team j
     * @param stateOut  receives IN / POINTS / OUT for each team
     * @param rivalsOut for POINTS teams, receives a bitmask of the teams whose
     *                  order against it comes down to total points; 0 otherwise
     */
    public void evaluate(int[] wins, int[] losses, int[] ties, int[][] h2h,
            int[] stateOut, long[] rivalsOut) {
        this.h2h = h2h;

        // Win percentage, stored as an exact fraction (2W + T) / 2G.
        for (int i = 0; i < n; i++) {
            order[i] = i;
            long games = (long) wins[i] + losses[i] + ties[i];
            if (games == 0) {
                num[i] = 0;
                den[i] = 1;
            } else {
                num[i] = 2L * wins[i] + ties[i];
                den[i] = 2L * games;
            }
        }
        sortDescending();

        int from = 0;
        while (from < n) {
            int to = tierEnd(from);
            if (to <= spots || from >= spots) {
                // The whole tier is on one side of the cut line.
                int s = to <= spots ? IN : OUT;
                for (int a = from; a < to; a++) {
                    stateOut[order[a]] = s;
                    rivalsOut[order[a]] = 0;
                }
            } else {
                resolveTier(from, to, stateOut, rivalsOut);
            }
            from = to;
        }
    }

    /** Teams order[from..to) share a win percentage and straddle the cut line. */
    private void resolveTier(int from, int to, int[] stateOut, long[] rivalsOut) {
        tier = 0;
        for (int a = from; a < to; a++) {
            int i = order[a];
            tier |= 1L << i;
            seen[i] = 0;
            rivals[i] = 0;
        }
        for (int a = from; a < to; a++) {
            int i = order[a];
            above[0][i] = lockedAbove[i] & tier;
        }

        seed(tier, from, 0);

        for (int a = from; a < to; a++) {
            int i = order[a];
            if (seen[i] == SEEN_IN) {
                stateOut[i] = IN;
                rivalsOut[i] = 0;
            } else if (seen[i] == SEEN_OUT) {
                stateOut[i] = OUT;
                rivalsOut[i] = 0;
            } else {
                stateOut[i] = POINTS;
                rivalsOut[i] = rivals[i];
            }
        }
    }

    /**
     * Give out seeds pos, pos+1, ... to the tied teams in {@code left}, following
     * every way the points-for steps can go.
     */
    private void seed(long left, int pos, int depth) {
        while (true) {
            int size = Long.bitCount(left);
            if (pos >= spots) {
                mark(left, SEEN_OUT);
                return;
            }
            if (pos + size <= spots) {
                mark(left, SEEN_IN);
                return;
            }

            // Step 1: head-to-head, when every pair met equally often.
            long contenders = left;
            if (playedEvenly(left)) {
                contenders = headToHeadLeaders(left);
            }

            // Step 2: points for, among the teams still level.
            long[] ab = above[depth];
            long candidates = 0;
            for (long m = contenders; m != 0; m &= m - 1) {
                int i = Long.numberOfTrailingZeros(m);
                if ((ab[i] & contenders) == 0) {
                    candidates |= 1L << i;
                }
            }

            if (Long.bitCount(candidates) == 1) {
                // Settled without depending on how points go.
                mark(candidates, SEEN_IN);
                left &= ~candidates;
                pos++;
                continue;
            }

            // Any candidate can top the others on points: follow each.
            for (long m = candidates; m != 0; m &= m - 1) {
                int i = Long.numberOfTrailingZeros(m);
                rivals[i] |= candidates & ~(1L << i);
            }
            long[] next = above[depth + 1];
            for (long m = candidates; m != 0; m &= m - 1) {
                int w = Long.numberOfTrailingZeros(m);
                long wBit = 1L << w;
                System.arraycopy(ab, 0, next, 0, n);
                placeAbove(next, w, contenders & ~wBit);
                seen[w] |= SEEN_IN;
                seed(left & ~wBit, pos + 1, depth + 1);
            }
            return;
        }
    }

    /** Record that team w finished ahead of every team in {@code losers} on points. */
    private static void placeAbove(long[] ab, int w, long losers) {
        long add = (1L << w) | ab[w];
        for (int x = 0; x < ab.length; x++) {
            if ((losers >> x & 1) != 0 || (ab[x] & losers) != 0) {
                ab[x] |= add;
            }
        }
    }

    private void mark(long teams, int bit) {
        for (long m = teams; m != 0; m &= m - 1) {
            seen[Long.numberOfTrailingZeros(m)] |= bit;
        }
    }

    /** Whether every pair of teams in the group met the same number of times. */
    private boolean playedEvenly(long group) {
        int expected = -1;
        for (long a = group; a != 0; a &= a - 1) {
            int i = Long.numberOfTrailingZeros(a);
            for (long b = a & (a - 1); b != 0; b &= b - 1) {
                int j = Long.numberOfTrailingZeros(b);
                if (expected < 0) {
                    expected = meetings[i][j];
                } else if (meetings[i][j] != expected) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Teams with the best head-to-head record against the rest of the group.
     * Every team played the same number of games against the group (it was
     * played evenly), so comparing 2W + T is enough.
     */
    private long headToHeadLeaders(long group) {
        long best = Long.MIN_VALUE;
        long leaders = 0;
        for (long a = group; a != 0; a &= a - 1) {
            int i = Long.numberOfTrailingZeros(a);
            long score = 0;
            for (long b = group; b != 0; b &= b - 1) {
                int j = Long.numberOfTrailingZeros(b);
                score += 2L * h2h[i][j] + gameTies[i][j];
            }
            if (score > best) {
                best = score;
                leaders = 1L << i;
            } else if (score == best) {
                leaders |= 1L << i;
            }
        }
        return leaders;
    }

    /** Index just past the run of teams starting at {@code from} with the same win percentage. */
    private int tierEnd(int from) {
        int first = order[from];
        int end = from + 1;
        while (end < n && compare(order[end], first) == 0) {
            end++;
        }
        return end;
    }

    /** Insertion sort of order[], highest win percentage first. */
    private void sortDescending() {
        for (int a = 1; a < n; a++) {
            int x = order[a];
            int b = a - 1;
            while (b >= 0 && compare(order[b], x) < 0) {
                order[b + 1] = order[b];
                b--;
            }
            order[b + 1] = x;
        }
    }

    private int compare(int i, int j) {
        return Long.compare(num[i] * den[j], num[j] * den[i]);
    }
}
