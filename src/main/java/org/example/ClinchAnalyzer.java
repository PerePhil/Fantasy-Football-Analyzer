package org.example;

import org.example.ScenarioEngine.Fate;
import org.example.ScenarioEngine.Result;
import org.example.ScenarioEngine.Status;
import org.example.models.League;
import org.example.models.Matchup;
import org.example.models.Team;
import org.example.utils.BooleanMinimizer;
import org.example.utils.BooleanMinimizer.Term;

import java.util.*;

/**
 * Turns the full search into clinch and elimination scenarios.
 * Every statement here is exact over the remaining win/loss outcomes.
 */
public class ClinchAnalyzer {
    private static final String RULE = "=".repeat(78);
    private static final String LINE = "-".repeat(78);

    private final League league;
    private final ScenarioEngine engine;
    private final Result result;

    public ClinchAnalyzer(League league, ScenarioEngine engine) {
        this.league = league;
        this.engine = engine;
        this.result = engine.run();
    }

    public Status getStatus(int teamId) {
        return result.status(teamId);
    }

    /** Short status label for the standings table. */
    public String getStatusLabel(int teamId) {
        Fate fate = result.fate(teamId);
        switch (fate) {
            case CLINCHED:
                return "CLINCHED";
            case ELIMINATED:
                return "ELIMINATED";
            case IN_UNLESS_POINTS:
                return "Alive - can only miss on points";
            case OUT_UNLESS_POINTS:
                return "Alive - needs points tiebreaker";
            case POINTS_DECIDE:
                return "Alive - decided by points";
            default:
                break;
        }
        Team team = league.getTeam(teamId);
        if (team.getRemainingOpponents().isEmpty()) {
            return "Alive - needs help";
        }
        switch (result.winOut(teamId)) {
            case CLINCHED:
                return "Alive - controls own destiny";
            case IN_UNLESS_POINTS:
                return "Alive - win out + points";
            default:
                return "Alive - needs help";
        }
    }

    /** Teams ordered by status, then win %, then points for. */
    public List<Team> getSortedTeams() {
        List<Team> teams = new ArrayList<>(league.getTeams().values());
        teams.sort(Comparator
                .comparingInt((Team t) -> statusRank(result.status(t.getTeamId())))
                .thenComparing(Comparator.comparingDouble(Team::getWinPercentage).reversed())
                .thenComparing(Comparator.comparingDouble(Team::getPointsFor).reversed()));
        return teams;
    }

    private static int statusRank(Status s) {
        switch (s) {
            case CLINCHED:
                return 0;
            case ALIVE:
                return 1;
            default:
                return 2;
        }
    }

    public String generateSummaryReport() {
        StringBuilder sb = new StringBuilder();
        sb.append('\n').append(RULE).append('\n');
        sb.append("PLAYOFF CLINCH REPORT\n");
        sb.append(RULE).append('\n');
        sb.append(league).append('\n');
        sb.append("Tiebreakers (ESPN, one seed at a time): win % -> head-to-head if all tied teams met equally -> points for\n");
        sb.append(RULE).append("\n\n");

        sb.append(String.format("%-30s %8s %9s  %s%n", "Team", "Record", "PF", "Status"));
        sb.append(LINE).append('\n');
        for (Team t : getSortedTeams()) {
            sb.append(String.format("%-30s %8s %9.2f  %s%n",
                    truncate(t.getTeamName(), 30), t.getRecord(), t.getPointsFor(),
                    getStatusLabel(t.getTeamId())));
        }
        sb.append(LINE).append('\n');
        sb.append(String.format("Remaining games: %d | Win/loss outcomes checked: %,d%n",
                engine.getGames().size(), engine.getTotalOutcomes()));
        sb.append("CLINCHED / ELIMINATED hold for every outcome, however points go.\n");
        return sb.toString();
    }

    public String generateClinchScenariosReport() {
        StringBuilder sb = new StringBuilder();
        sb.append('\n').append(RULE).append('\n');
        sb.append("CLINCH SCENARIOS\n");
        sb.append(RULE).append("\n\n");

        boolean any = false;
        for (Team t : getSortedTeams()) {
            if (result.status(t.getTeamId()) == Status.ALIVE) {
                any = true;
                sb.append(getTeamScenarios(t.getTeamId())).append('\n');
            }
        }
        if (!any) {
            sb.append("Every team has clinched or been eliminated.\n");
        }
        return sb.toString();
    }

    /** Full scenario breakdown for one team. */
    public String getTeamScenarios(int teamId) {
        Team team = league.getTeam(teamId);
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("### %s (%s, %.2f PF) - %s%n",
                team.getTeamName(), team.getRecord(), team.getPointsFor(), getStatusLabel(teamId)));

        Fate fate = result.fate(teamId);
        if (fate == Fate.IN_UNLESS_POINTS) {
            sb.append("  Makes the playoffs in every outcome unless a total-points tiebreaker goes against them.\n");
        } else if (fate == Fate.OUT_UNLESS_POINTS) {
            sb.append("  Misses the playoffs in every outcome unless they win a total-points tiebreaker.\n");
        } else if (fate == Fate.POINTS_DECIDE) {
            sb.append("  Every outcome comes down to a total-points tiebreaker.\n");
        }

        if (!team.getRemainingOpponents().isEmpty()) {
            sb.append(String.format("  Win out:  %s%n", describe(result.winOut(teamId))));
            sb.append(String.format("  Lose out: %s%n", describe(result.loseOut(teamId))));
        }

        appendWeekScenarios(sb, teamId);
        appendMustHaves(sb, teamId);
        appendPointsRivals(sb, team);
        return sb.toString();
    }

    private void appendWeekScenarios(StringBuilder sb, int teamId) {
        int k = engine.getWeekGameCount();
        if (k == 0) {
            return;
        }
        boolean finalWeek = engine.getGames().size() == k;
        Map<Fate, List<Integer>> byFate = new EnumMap<>(Fate.class);
        for (int o = 0; o < (1 << k); o++) {
            byFate.computeIfAbsent(result.fateAfterWeek(teamId, o), f -> new ArrayList<>()).add(o);
        }

        sb.append(String.format("  Week %d%s:%n", engine.getNextWeek(), finalWeek ? " (final week)" : ""));
        appendCondition(sb, "Clinches if", byFate.get(Fate.CLINCHED), k);
        appendCondition(sb, "Eliminated if", byFate.get(Fate.ELIMINATED), k);
        appendCondition(sb, "In unless they lose a points tiebreaker if", byFate.get(Fate.IN_UNLESS_POINTS), k);
        appendCondition(sb, "Out unless they win a points tiebreaker if", byFate.get(Fate.OUT_UNLESS_POINTS), k);
        appendCondition(sb, "Decided by a points tiebreaker if", byFate.get(Fate.POINTS_DECIDE), k);
        if (!byFate.containsKey(Fate.CLINCHED) && !byFate.containsKey(Fate.ELIMINATED)
                && !byFate.containsKey(Fate.IN_UNLESS_POINTS) && !byFate.containsKey(Fate.OUT_UNLESS_POINTS)
                && !byFate.containsKey(Fate.POINTS_DECIDE)) {
            sb.append("    Can't clinch or be eliminated this week.\n");
        }
    }

    private void appendCondition(StringBuilder sb, String label, List<Integer> outcomes, int k) {
        if (outcomes == null || outcomes.isEmpty()) {
            return;
        }
        sb.append("    ").append(label).append(":\n");
        List<Term> terms = BooleanMinimizer.minimize(k, outcomes);
        boolean first = true;
        for (Term term : terms) {
            sb.append(first ? "      - " : "      - OR ").append(describe(term)).append('\n');
            first = false;
        }
    }

    private void appendMustHaves(StringBuilder sb, int teamId) {
        Map<Integer, Boolean> must = result.mustHaveResults(teamId);
        if (must.isEmpty()) {
            return;
        }
        sb.append("  Must happen to stay alive:\n");
        for (Map.Entry<Integer, Boolean> e : must.entrySet()) {
            Matchup m = engine.getGames().get(e.getKey());
            sb.append(String.format("    - Week %d: %s%n", m.getWeek(), describe(m, e.getValue())));
        }
    }

    private void appendPointsRivals(StringBuilder sb, Team team) {
        List<Integer> rivals = result.pointsRivals(team.getTeamId());
        if (rivals.isEmpty()) {
            return;
        }
        sb.append("  Can end up in a total-points tiebreaker with:\n");
        for (int id : rivals) {
            Team other = league.getTeam(id);
            double diff = team.getPointsFor() - other.getPointsFor();
            String gap = diff >= 0
                    ? String.format("%s leads by %.2f", team.getTeamName(), diff)
                    : String.format("%s leads by %.2f", other.getTeamName(), -diff);
            sb.append(String.format("    - %s (%s)%n", other.getTeamName(), gap));
        }
    }

    private String describe(Term term) {
        if (term.care() == 0) {
            return "any results";
        }
        List<String> parts = new ArrayList<>();
        for (int g = 0; g < engine.getWeekGameCount(); g++) {
            if ((term.care() >> g & 1) != 0) {
                boolean homeWins = (term.value() >> g & 1) == 0;
                parts.add(describe(engine.getGames().get(g), homeWins));
            }
        }
        return String.join(" AND ", parts);
    }

    private String describe(Matchup m, boolean homeWins) {
        Team winner = league.getTeam(homeWins ? m.getHomeTeamId() : m.getAwayTeamId());
        Team loser = league.getTeam(homeWins ? m.getAwayTeamId() : m.getHomeTeamId());
        return winner.getTeamName() + " beats " + loser.getTeamName();
    }

    private static String describe(Fate fate) {
        switch (fate) {
            case CLINCHED:
                return "clinches";
            case IN_UNLESS_POINTS:
                return "in unless they lose a points tiebreaker";
            case OUT_UNLESS_POINTS:
                return "out unless they win a points tiebreaker";
            case POINTS_DECIDE:
                return "decided by a points tiebreaker";
            case ELIMINATED:
                return "eliminated";
            case UNDECIDED:
                return "depends on other results";
            default:
                return "n/a";
        }
    }

    // ------------------------------------------------------------------
    // Group-chat (SMS) report
    // ------------------------------------------------------------------

    /** Fates in the order the SMS report lists them, with their short labels. */
    private static final Fate[] SMS_FATES = {
            Fate.CLINCHED, Fate.IN_UNLESS_POINTS, Fate.POINTS_DECIDE, Fate.OUT_UNLESS_POINTS, Fate.ELIMINATED };
    private static final String[] SMS_LABELS = { "IN", "IN*", "PF", "OUT*", "OUT" };

    /**
     * Short plain-text summary meant to be pasted into a group chat: team
     * abbreviations, one block per team still alive, and this week's
     * conditions written as "X>Y" (X beats Y).
     */
    public String generateSmsReport() {
        Map<Integer, String> ab = abbreviations();
        int k = engine.getWeekGameCount();
        List<Team> teams = getSortedTeams();
        StringBuilder sb = new StringBuilder();

        sb.append(league.getLeagueName());
        if (k == 0) {
            sb.append(" - final");
        } else {
            sb.append(" - Wk ").append(engine.getNextWeek());
            if (engine.getGames().size() == k) {
                sb.append(" (last wk)");
            }
        }
        sb.append(", top ").append(engine.getPlayoffSpots()).append(" in\n");

        List<String> in = new ArrayList<>(), out = new ArrayList<>();
        for (Team t : teams) {
            Status st = result.status(t.getTeamId());
            String entry = ab.get(t.getTeamId()) + " " + t.getRecord();
            if (st == Status.CLINCHED) {
                in.add(entry);
            } else if (st == Status.ELIMINATED) {
                out.add(entry);
            }
        }
        if (!in.isEmpty()) {
            sb.append("IN: ").append(String.join(", ", in)).append('\n');
        }
        if (!out.isEmpty()) {
            sb.append("OUT: ").append(String.join(", ", out)).append('\n');
        }

        boolean usedPoints = false;
        boolean usedGames = false;
        for (Team t : teams) {
            int id = t.getTeamId();
            if (result.status(id) != Status.ALIVE) {
                continue;
            }
            sb.append('\n').append(ab.get(id)).append(' ').append(t.getRecord()).append('\n');
            if (k == 0) {
                sb.append(" ").append(smsLabel(result.fate(id))).append('\n');
                usedPoints = true;
                continue;
            }
            Map<Fate, List<Integer>> byFate = new EnumMap<>(Fate.class);
            for (int o = 0; o < (1 << k); o++) {
                byFate.computeIfAbsent(result.fateAfterWeek(id, o), f -> new ArrayList<>()).add(o);
            }
            boolean any = false;
            for (int f = 0; f < SMS_FATES.length; f++) {
                List<Integer> outcomes = byFate.get(SMS_FATES[f]);
                if (outcomes == null) {
                    continue;
                }
                any = true;
                usedPoints |= f >= 1 && f <= 3;
                String cond = smsCondition(id, BooleanMinimizer.minimize(k, outcomes), ab);
                usedGames |= cond.contains(">");
                sb.append(' ').append(SMS_LABELS[f]).append(": ").append(cond).append('\n');
            }
            if (!any) {
                sb.append(" Nothing settled this wk\n");
            } else if (byFate.containsKey(Fate.UNDECIDED)) {
                sb.append(" Else: still alive\n");
            }
        }

        if (usedGames || usedPoints) {
            sb.append('\n');
            List<String> legend = new ArrayList<>();
            if (usedGames) {
                legend.add("W/L = own game, X>Y = X beats Y");
            }
            if (usedPoints) {
                legend.add("PF = points-for tiebreak decides, * = unless PF tiebreak flips it");
            }
            sb.append(String.join(". ", legend)).append('\n');
        }
        return sb.toString();
    }

    private static String smsLabel(Fate fate) {
        for (int f = 0; f < SMS_FATES.length; f++) {
            if (SMS_FATES[f] == fate) {
                return SMS_LABELS[f] + (f >= 1 && f <= 3 ? " (PF tiebreak)" : "");
            }
        }
        return "TBD";
    }

    /** "W & (A>B or C>D)"-style condition for one team from minimized terms. */
    private String smsCondition(int teamId, List<Term> terms, Map<Integer, String> ab) {
        List<String> owns = new ArrayList<>();          // "W", "L" or "" per term
        List<List<String>> others = new ArrayList<>();  // other games per term
        for (Term term : terms) {
            if (term.care() == 0) {
                return "any result";
            }
            String own = "";
            List<String> parts = new ArrayList<>();
            for (int g = 0; g < engine.getWeekGameCount(); g++) {
                if ((term.care() >> g & 1) == 0) {
                    continue;
                }
                Matchup m = engine.getGames().get(g);
                boolean homeWins = (term.value() >> g & 1) == 0;
                int winner = homeWins ? m.getHomeTeamId() : m.getAwayTeamId();
                int loser = homeWins ? m.getAwayTeamId() : m.getHomeTeamId();
                if (winner == teamId) {
                    own = "W";
                } else if (loser == teamId) {
                    own = "L";
                } else {
                    parts.add(ab.get(winner) + ">" + ab.get(loser));
                }
            }
            owns.add(own);
            others.add(parts);
        }

        // Every alternative needs the same own result (and has other games): factor it out.
        String shared = owns.get(0);
        boolean factor = terms.size() > 1 && !shared.isEmpty();
        for (int i = 0; i < terms.size() && factor; i++) {
            factor = owns.get(i).equals(shared) && !others.get(i).isEmpty();
        }
        if (factor) {
            List<String> alts = new ArrayList<>();
            for (List<String> parts : others) {
                String alt = String.join(" & ", parts);
                alts.add(parts.size() > 1 ? "(" + alt + ")" : alt);
            }
            return shared + " & (" + String.join(" or ", alts) + ")";
        }

        // Alternatives that depend on the team's own game come first.
        List<String[]> alts = new ArrayList<>();
        for (int i = 0; i < terms.size(); i++) {
            List<String> parts = new ArrayList<>(others.get(i));
            if (!owns.get(i).isEmpty()) {
                parts.add(0, owns.get(i));
            }
            String alt = String.join(" & ", parts);
            alts.add(new String[] { owns.get(i).isEmpty() ? "1" : "0",
                    terms.size() > 1 && parts.size() > 1 ? "(" + alt + ")" : alt });
        }
        alts.sort(Comparator.comparing((String[] a) -> a[0]));
        List<String> out = new ArrayList<>();
        for (String[] a : alts) {
            out.add(a[1]);
        }
        return String.join(" or ", out);
    }

    /** Unique short name per team: ESPN's abbreviation, else one made from the name. */
    Map<Integer, String> abbreviations() {
        Map<Integer, String> out = new HashMap<>();
        Set<String> used = new HashSet<>();
        List<Team> teams = new ArrayList<>(league.getTeams().values());
        teams.sort(Comparator.comparingInt(Team::getTeamId));
        for (Team t : teams) {
            String base = t.getAbbrev() != null && !t.getAbbrev().isBlank()
                    ? t.getAbbrev().replaceAll("\\s+", "")
                    : makeAbbrev(t.getTeamName());
            String name = base;
            for (int i = 2; used.contains(name.toUpperCase()); i++) {
                name = base + i;
            }
            used.add(name.toUpperCase());
            out.put(t.getTeamId(), name);
        }
        return out;
    }

    /** Initials of a multi-word name (up to 4), else the first 4 letters, upper case. */
    static String makeAbbrev(String name) {
        String[] words = name.replaceAll("[^A-Za-z0-9 ]", "").trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        if (words.length >= 2) {
            for (String w : words) {
                if (!w.isEmpty() && sb.length() < 4) {
                    sb.append(w.charAt(0));
                }
            }
        } else if (words.length == 1) {
            sb.append(words[0], 0, Math.min(4, words[0].length()));
        }
        return sb.length() == 0 ? "TEAM" : sb.toString().toUpperCase();
    }

    /** Remaining schedule, for verbose output. */
    public String getRemainingSchedule() {
        StringBuilder sb = new StringBuilder();
        int week = -1;
        for (Matchup m : engine.getGames()) {
            if (m.getWeek() != week) {
                week = m.getWeek();
                sb.append(String.format("Week %d%n", week));
            }
            sb.append(String.format("  %s vs %s%n",
                    league.getTeam(m.getHomeTeamId()).getTeamName(),
                    league.getTeam(m.getAwayTeamId()).getTeamName()));
        }
        return sb.toString();
    }

    private static String truncate(String str, int maxLength) {
        return str.length() <= maxLength ? str : str.substring(0, maxLength - 3) + "...";
    }
}
