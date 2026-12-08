package org.example;

import org.example.ScenarioEngine.Fate;
import org.example.ScenarioEngine.Result;
import org.example.ScenarioEngine.Status;
import org.example.models.League;
import org.example.models.Matchup;
import org.example.models.Team;
import org.example.utils.BooleanMinimizer;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ScenarioEngineTest {

    // ---------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------

    /** records[i] = {wins, losses}; team ids are 1..n; pf[i] = points for. */
    static League league(int spots, int[][] records, double[] pf) {
        League lg = new League(1, "Test", 2026, spots, 10, 15, 14);
        for (int i = 0; i < records.length; i++) {
            Team t = new Team(i + 1, String.valueOf((char) ('A' + i)));
            t.setWins(records[i][0]);
            t.setLosses(records[i][1]);
            t.setPointsFor(pf[i]);
            lg.addTeam(t);
        }
        return lg;
    }

    static void game(League lg, int week, int home, int away) {
        lg.addMatchup(new Matchup(week, home, away));
        lg.getTeam(home).addRemainingOpponent(away);
        lg.getTeam(away).addRemainingOpponent(home);
    }

    static void beat(League lg, int winner, int loser) {
        lg.getTeam(winner).recordHeadToHeadWin(loser);
        lg.getTeam(loser).recordHeadToHeadLoss(winner);
    }

    // ---------------------------------------------------------------
    // Cases the old bounds check got wrong
    // ---------------------------------------------------------------

    @Test
    void clinchesWhenTheOnlyThreatsPlayEachOther() {
        // 2 spots. B and C play each other twice, so they can't both reach A's 5 wins.
        League lg = league(2, new int[][] { { 5, 3 }, { 4, 4 }, { 3, 5 }, { 0, 8 } }, new double[] { 1, 2, 3, 4 });
        game(lg, 9, 1, 4);
        game(lg, 9, 2, 3);
        game(lg, 10, 1, 4);
        game(lg, 10, 2, 3);
        Result r = new ScenarioEngine(lg).run();
        assertEquals(Status.CLINCHED, r.status(1));
        assertEquals(Status.ELIMINATED, r.status(4));
    }

    @Test
    void eliminatedWhenLeadersPlayEachOther() {
        // 1 spot. B and C are both on 4 wins and play each other, so one reaches 5; X tops out at 4.
        League lg = league(1, new int[][] { { 3, 6 }, { 4, 5 }, { 4, 5 }, { 0, 9 } }, new double[] { 1, 2, 3, 4 });
        game(lg, 10, 1, 4);
        game(lg, 10, 2, 3);
        Result r = new ScenarioEngine(lg).run();
        assertEquals(Status.ELIMINATED, r.status(1));
    }

    // ---------------------------------------------------------------
    // Tiebreakers
    // ---------------------------------------------------------------

    @Test
    void threeWayHeadToHeadCycleGoesToPointsWhenSeasonIsOver() {
        // A beat B, B beat C, C beat A: head-to-head can't split them, so points decide.
        League lg = league(1, new int[][] { { 8, 6 }, { 8, 6 }, { 8, 6 }, { 2, 12 } },
                new double[] { 1300, 1500, 1400, 1600 });
        beat(lg, 1, 2);
        beat(lg, 2, 3);
        beat(lg, 3, 1);
        Result r = new ScenarioEngine(lg).run();
        assertEquals(Status.CLINCHED, r.status(2)); // most points among the tied teams
        assertEquals(Status.ELIMINATED, r.status(1));
        assertEquals(Status.ELIMINATED, r.status(3));
    }

    @Test
    void threeWayTieUsesCombinedHeadToHead() {
        // A is 2-0 against B and C combined, so A wins the tie despite the fewest points.
        League lg = league(1, new int[][] { { 8, 6 }, { 8, 6 }, { 8, 6 } }, new double[] { 1000, 1500, 1400 });
        beat(lg, 1, 2);
        beat(lg, 1, 3);
        beat(lg, 2, 3);
        Result r = new ScenarioEngine(lg).run();
        assertEquals(Status.CLINCHED, r.status(1));
    }

    @Test
    void headToHeadSkippedWhenTiedTeamsDidNotAllMeet() {
        // ESPN's own example: A beat B, D beat A, B and D never met. All 7-5.
        // Head-to-head is invalid for the three, so B takes the first seed on points;
        // then it resets and D beats A head-to-head.
        double[] pf = { 825, 918, 720 };
        League one = league(1, new int[][] { { 7, 5 }, { 7, 5 }, { 7, 5 } }, pf);
        beat(one, 1, 2);
        beat(one, 3, 1);
        Result r1 = new ScenarioEngine(one).run();
        assertEquals(Status.ELIMINATED, r1.status(1));
        assertEquals(Status.CLINCHED, r1.status(2)); // most points, though 0-1 head-to-head
        assertEquals(Status.ELIMINATED, r1.status(3)); // 1-0 head-to-head isn't enough

        League two = league(2, new int[][] { { 7, 5 }, { 7, 5 }, { 7, 5 } }, pf);
        beat(two, 1, 2);
        beat(two, 3, 1);
        Result r2 = new ScenarioEngine(two).run();
        assertEquals(Status.ELIMINATED, r2.status(1)); // more points than D, but lost to D
        assertEquals(Status.CLINCHED, r2.status(2));
        assertEquals(Status.CLINCHED, r2.status(3));
    }

    @Test
    void headToHeadUsedWhenEveryPairMetTwice() {
        // A swept B and C; B and C split. Every pair met twice, so A wins on head-to-head.
        League lg = league(1, new int[][] { { 8, 6 }, { 8, 6 }, { 8, 6 } }, new double[] { 1000, 1500, 1400 });
        beat(lg, 1, 2);
        beat(lg, 1, 2);
        beat(lg, 1, 3);
        beat(lg, 1, 3);
        beat(lg, 2, 3);
        beat(lg, 3, 2);
        Result r = new ScenarioEngine(lg).run();
        assertEquals(Status.CLINCHED, r.status(1));
    }

    @Test
    void unevenMeetingsGoStraightToPoints() {
        // Same results, but A and B met three times: head-to-head is invalid, B has the most points.
        League lg = league(1, new int[][] { { 8, 6 }, { 8, 6 }, { 8, 6 } }, new double[] { 1000, 1500, 1400 });
        beat(lg, 1, 2);
        beat(lg, 1, 2);
        beat(lg, 2, 1);
        beat(lg, 1, 3);
        beat(lg, 1, 3);
        beat(lg, 2, 3);
        beat(lg, 3, 2);
        Result r = new ScenarioEngine(lg).run();
        assertEquals(Status.CLINCHED, r.status(2));
        assertEquals(Status.ELIMINATED, r.status(1));
    }

    @Test
    void openPointsTieIsPointsDependentAndHeadToHeadSettlesIt() {
        // 1 spot, final week. A and B both 5-4; A plays C, B plays D (both winless).
        League lg = league(1, new int[][] { { 5, 4 }, { 5, 4 }, { 0, 9 }, { 0, 9 } },
                new double[] { 1000, 1200, 1, 1 });
        game(lg, 10, 1, 3); // game 0
        game(lg, 10, 2, 4); // game 1
        ScenarioEngine e = new ScenarioEngine(lg);
        Result r = e.run();
        // Bits: game0 then game1, 0 = home wins.
        assertEquals(Fate.CLINCHED, r.fateAfterWeek(1, 0b10));          // A wins, B loses
        assertEquals(Fate.POINTS_DECIDE, r.fateAfterWeek(1, 0b00));     // both win: down to points
        assertEquals(Fate.POINTS_DECIDE, r.fateAfterWeek(1, 0b11));     // both lose: down to points
        assertEquals(Fate.ELIMINATED, r.fateAfterWeek(1, 0b01));        // A loses, B wins
        assertEquals(List.of(2), r.pointsRivals(1));

        // Same week, but A already beat B: A clinches with any win.
        League lg2 = league(1, new int[][] { { 5, 4 }, { 5, 4 }, { 0, 9 }, { 0, 9 } },
                new double[] { 1000, 1200, 1, 1 });
        beat(lg2, 1, 2);
        game(lg2, 10, 1, 3);
        game(lg2, 10, 2, 4);
        Result r2 = new ScenarioEngine(lg2).run();
        assertEquals(Fate.CLINCHED, r2.fateAfterWeek(1, 0b00));
        assertEquals(Fate.CLINCHED, r2.fateAfterWeek(1, 0b10));
        assertTrue(r2.pointsRivals(1).isEmpty());
        assertEquals(Fate.CLINCHED, r2.winOut(1));
    }

    @Test
    void lockedPointsLeadIsNotPointsDependent() {
        // A and B tie on record, no head-to-head. B leads on points and A has no games left,
        // so A can't catch up even though B is still playing.
        League lg = league(1, new int[][] { { 6, 4 }, { 5, 4 }, { 0, 9 } }, new double[] { 1000, 1200, 1 });
        game(lg, 10, 2, 3);
        Result r = new ScenarioEngine(lg).run();
        assertEquals(Fate.CLINCHED, r.fateAfterWeek(1, 0b1)); // B loses
        assertEquals(Fate.ELIMINATED, r.fateAfterWeek(1, 0b0)); // B wins: 6-4 each, B ahead for good
    }

    // ---------------------------------------------------------------
    // Group-chat summary
    // ---------------------------------------------------------------

    @Test
    void smsReportUsesAbbreviationsAndShortConditions() {
        // Same final week as above: A and B 5-4 for one spot, A plays C, B plays D.
        League lg = league(1, new int[][] { { 5, 4 }, { 5, 4 }, { 0, 9 }, { 0, 9 } },
                new double[] { 1000, 1200, 1, 1 });
        lg.getTeam(1).setAbbrev("ACE");
        lg.getTeam(2).setAbbrev("BOB");
        // C and D have no abbreviation: made from the name ("C", "D").
        game(lg, 10, 1, 3);
        game(lg, 10, 2, 4);
        String sms = new ClinchAnalyzer(lg, new ScenarioEngine(lg)).generateSmsReport();
        assertTrue(sms.startsWith("Test - Wk 10 (last wk), top 1 in\n"), sms);
        assertTrue(sms.contains("OUT: C 0-9, D 0-9\n"), sms);
        assertTrue(sms.contains("ACE 5-4\n IN: W & D>BOB\n"), sms);
        assertTrue(sms.contains(" PF: (W & BOB>D) or (L & D>BOB)\n"), sms);
        assertTrue(sms.contains(" OUT: L & BOB>D\n"), sms);
        assertFalse(sms.contains("A 5-4"), sms); // full names not used when abbreviations exist
    }

    @Test
    void generatedAbbreviations() {
        assertEquals("AGO", ClinchAnalyzer.makeAbbrev("A Golden Opportunity"));
        assertEquals("MILL", ClinchAnalyzer.makeAbbrev("MillerTime"));
        assertEquals("RPD", ClinchAnalyzer.makeAbbrev("Rickie's Professional Diddlers"));
        assertEquals("TEAM", ClinchAnalyzer.makeAbbrev("!!!"));
    }

    // ---------------------------------------------------------------
    // Week conditions
    // ---------------------------------------------------------------

    @Test
    void minimizerProducesShortConditions() {
        // True when bit0 == 0, regardless of bit1: one term on bit 0.
        List<BooleanMinimizer.Term> t = BooleanMinimizer.minimize(2, List.of(0b00, 0b10));
        assertEquals(List.of(new BooleanMinimizer.Term(0, 0b01)), t);
        // XOR needs two terms.
        assertEquals(2, BooleanMinimizer.minimize(2, List.of(0b01, 0b10)).size());
        // Always true.
        assertEquals(List.of(new BooleanMinimizer.Term(0, 0)), BooleanMinimizer.minimize(1, List.of(0, 1)));
    }

    // ---------------------------------------------------------------
    // Cross-check against an independent brute force
    // ---------------------------------------------------------------

    @Test
    void matchesReferenceOnRandomLeagues() {
        Random rnd = new Random(7);
        for (int trial = 0; trial < 300; trial++) {
            int n = 4 + rnd.nextInt(3);           // 4..6 teams
            int spots = 1 + rnd.nextInt(n - 1);
            int weeks = 1 + rnd.nextInt(2);
            int[][] rec = new int[n][2];
            double[] pf = new double[n];
            for (int i = 0; i < n; i++) {
                rec[i][0] = rnd.nextInt(4);
                rec[i][1] = 3 - rec[i][0];
                pf[i] = 900 + rnd.nextInt(400) + i * 0.001; // distinct
            }
            League lg = league(spots, rec, pf);
            for (int i = 1; i <= n; i++)
                for (int j = 1; j <= n; j++)
                    if (i != j && rnd.nextInt(4) == 0)
                        beat(lg, i, j);
            List<int[]> games = new ArrayList<>();
            for (int w = 0; w < weeks; w++) {
                List<Integer> ids = new ArrayList<>();
                for (int i = 1; i <= n; i++)
                    ids.add(i);
                Collections.shuffle(ids, rnd);
                for (int p = 0; p + 1 < ids.size(); p += 2) {
                    game(lg, 10 + w, ids.get(p), ids.get(p + 1));
                    games.add(new int[] { 10 + w, ids.get(p), ids.get(p + 1) });
                }
            }

            ScenarioEngine e = new ScenarioEngine(lg);
            Result r = e.run();
            Reference ref = new Reference(lg, e.getGames(), spots);
            for (int id = 1; id <= n; id++) {
                assertEquals(ref.fate(id, -1), r.fate(id), "trial " + trial + " team " + id);
                for (int o = 0; o < (1 << e.getWeekGameCount()); o++) {
                    assertEquals(ref.fate(id, o), r.fateAfterWeek(id, o),
                            "trial " + trial + " team " + id + " week outcome " + o);
                }
            }
        }
    }

    /**
     * Independent check: for each outcome, rank the teams under every finishing
     * order of points for that the current totals allow, with ESPN's seeding
     * rules applied directly. In for every order = IN, out for every order = OUT.
     */
    static final class Reference {
        final League lg;
        final List<Matchup> games;
        final int spots;
        final int weekGames;

        Reference(League lg, List<Matchup> games, int spots) {
            this.lg = lg;
            this.games = games;
            this.spots = spots;
            int k = 0;
            while (k < games.size() && games.get(k).getWeek() == games.get(0).getWeek())
                k++;
            this.weekGames = k;
        }

        Fate fate(int teamId, int weekOutcome) {
            int seen = 0;
            for (long o = 0; o < (1L << games.size()); o++) {
                if (weekOutcome >= 0 && (o & ((1L << weekGames) - 1)) != weekOutcome)
                    continue;
                seen |= outcome(teamId, o);
            }
            if (seen == 1)
                return Fate.CLINCHED;
            if (seen == 4)
                return Fate.ELIMINATED;
            if (seen == 2)
                return Fate.POINTS_DECIDE;
            if ((seen & 4) == 0)
                return Fate.IN_UNLESS_POINTS;
            if ((seen & 1) == 0)
                return Fate.OUT_UNLESS_POINTS;
            return Fate.UNDECIDED;
        }

        /** 1 = in for every points order, 4 = out for every one, 2 = depends. */
        int outcome(int teamId, long outcome) {
            Map<Integer, Team> t = new HashMap<>();
            for (Team x : lg.getTeams().values())
                t.put(x.getTeamId(), new Team(x));
            Set<Integer> playing = new HashSet<>();
            for (int g = 0; g < games.size(); g++) {
                Matchup m = games.get(g);
                boolean homeWins = (outcome >> g & 1) == 0;
                int w = homeWins ? m.getHomeTeamId() : m.getAwayTeamId();
                int l = homeWins ? m.getAwayTeamId() : m.getHomeTeamId();
                t.get(w).addWin();
                t.get(l).addLoss();
                t.get(w).recordHeadToHeadWin(l);
                t.get(l).recordHeadToHeadLoss(w);
                playing.add(w);
                playing.add(l);
            }
            List<Team> teams = new ArrayList<>(t.values());
            boolean in = false, out = false;
            for (List<Team> pfOrder : permutations(teams)) {
                if (!possible(pfOrder, playing))
                    continue;
                Map<Team, Integer> pfRank = new HashMap<>(); // lower = more points
                for (int i = 0; i < pfOrder.size(); i++)
                    pfRank.put(pfOrder.get(i), i);
                List<Team> order = rank(new ArrayList<>(teams), pfRank);
                boolean made = false;
                for (int i = 0; i < spots; i++)
                    made |= order.get(i).getTeamId() == teamId;
                in |= made;
                out |= !made;
            }
            return in && out ? 2 : in ? 1 : 4;
        }

        /** A team with no games left can't finish above a team that already has more points. */
        static boolean possible(List<Team> pfOrder, Set<Integer> playing) {
            for (int i = 0; i < pfOrder.size(); i++) {
                Team hi = pfOrder.get(i);
                for (int j = i + 1; j < pfOrder.size(); j++) {
                    Team lo = pfOrder.get(j);
                    if (!playing.contains(hi.getTeamId()) && lo.getPointsFor() > hi.getPointsFor())
                        return false;
                }
            }
            return true;
        }

        static List<List<Team>> permutations(List<Team> teams) {
            List<List<Team>> out = new ArrayList<>();
            permute(new ArrayList<>(teams), 0, out);
            return out;
        }

        static void permute(List<Team> a, int k, List<List<Team>> out) {
            if (k == a.size()) {
                out.add(new ArrayList<>(a));
                return;
            }
            for (int i = k; i < a.size(); i++) {
                Collections.swap(a, k, i);
                permute(a, k + 1, out);
                Collections.swap(a, k, i);
            }
        }

        /** ESPN seeding: win %, then one seed at a time among tied teams. */
        static List<Team> rank(List<Team> teams, Map<Team, Integer> pfRank) {
            teams.sort(Comparator.comparingDouble(Team::getWinPercentage).reversed());
            List<Team> out = new ArrayList<>();
            int i = 0;
            while (i < teams.size()) {
                int j = i;
                while (j < teams.size() && teams.get(j).getWinPercentage() == teams.get(i).getWinPercentage())
                    j++;
                List<Team> group = new ArrayList<>(teams.subList(i, j));
                while (!group.isEmpty()) {
                    Team next = nextSeed(group, pfRank);
                    out.add(next);
                    group.remove(next);
                }
                i = j;
            }
            return out;
        }

        static Team nextSeed(List<Team> group, Map<Team, Integer> pfRank) {
            List<Team> contenders = group;
            if (group.size() > 1 && evenlyPlayed(group)) {
                Map<Team, Integer> h2hWins = new HashMap<>();
                for (Team a : group) {
                    int w = 0;
                    for (Team b : group)
                        w += a.getHeadToHeadWins(b.getTeamId());
                    h2hWins.put(a, w);
                }
                int best = Collections.max(h2hWins.values());
                contenders = new ArrayList<>();
                for (Team a : group)
                    if (h2hWins.get(a) == best)
                        contenders.add(a);
            }
            return Collections.min(contenders, Comparator.comparingInt(pfRank::get));
        }

        static boolean evenlyPlayed(List<Team> group) {
            Set<Integer> counts = new HashSet<>();
            for (int a = 0; a < group.size(); a++)
                for (int b = a + 1; b < group.size(); b++) {
                    Team x = group.get(a), y = group.get(b);
                    counts.add(x.getHeadToHeadWins(y.getTeamId()) + y.getHeadToHeadWins(x.getTeamId()));
                }
            return counts.size() <= 1;
        }
    }
}
