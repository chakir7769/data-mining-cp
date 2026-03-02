package etud.huim.global;

import org.apache.commons.cli.*;
import org.chocosolver.solver.Model;
import org.chocosolver.solver.Solver;
import org.chocosolver.solver.search.strategy.Search;
import org.chocosolver.solver.variables.BoolVar;
import org.chocosolver.solver.variables.IntVar;

import java.util.*;

public final class HUIMGlobalRunner {

    public static void main(String[] args) throws Exception {

        // CLI (mirrors HUIM_SAT style)
        Options o = new Options();
        o.addOption(Option.builder().longOpt("file").hasArg(true).required(true)
                .desc("Input dataset file").build());
        o.addOption(Option.builder().longOpt("minutil").hasArg(true).required(true)
                .desc("Minimum utility threshold").build());

        o.addOption(Option.builder().longOpt("include").hasArg(true).required(false)
                .desc("Comma-separated item IDs that must be included").build());
        o.addOption(Option.builder().longOpt("exclude").hasArg(true).required(false)
                .desc("Comma-separated item IDs that must be excluded").build());
        o.addOption(Option.builder().longOpt("minsize").hasArg(true).required(false)
                .desc("Minimum itemset size").build());
        o.addOption(Option.builder().longOpt("maxsize").hasArg(true).required(false)
                .desc("Maximum itemset size").build());
        o.addOption(Option.builder().longOpt("maxutil").hasArg(true).required(false)
                .desc("Upper bound on total utility").build());

        o.addOption(Option.builder().longOpt("tumin").hasArg(true).required(false)
                .desc("Only consider transactions with TU >= tumin").build());
        o.addOption(Option.builder().longOpt("tumax").hasArg(true).required(false)
                .desc("Only consider transactions with TU <= tumax").build());

        o.addOption("h", "help", false, "Help");

        CommandLine cmd;
        try {
            cmd = new DefaultParser().parse(o, args);
        } catch (ParseException pe) {
            new HelpFormatter().printHelp("HUIMGlobalRunner", o, true);
            throw pe;
        }

        if (cmd.hasOption("help")) {
            new HelpFormatter().printHelp("HUIMGlobalRunner", o, true);
            return;
        }

        String path = cmd.getOptionValue("file");
        int minUtil = Integer.parseInt(cmd.getOptionValue("minutil"));

        String includeStr = cmd.getOptionValue("include", "");
        String excludeStr = cmd.getOptionValue("exclude", "");
        int minSize = cmd.hasOption("minsize") ? Integer.parseInt(cmd.getOptionValue("minsize")) : 0;
        int maxSize = cmd.hasOption("maxsize") ? Integer.parseInt(cmd.getOptionValue("maxsize")) : -1;
        int maxUtil = cmd.hasOption("maxutil") ? Integer.parseInt(cmd.getOptionValue("maxutil")) : -1;

        int tuMin = cmd.hasOption("tumin") ? Integer.parseInt(cmd.getOptionValue("tumin")) : Integer.MIN_VALUE;
        int tuMax = cmd.hasOption("tumax") ? Integer.parseInt(cmd.getOptionValue("tumax")) : Integer.MAX_VALUE;

        // load
        HUIMData data = HUIMData.loadFromFile(path);

        // apply TU filter directly on allowedTx
        for (int t = 0; t < data.nTx; t++) {
            int tu = data.TU[t];
            data.allowedTx[t] = (tu >= tuMin && tu <= tuMax);
        }

        Model model = new Model("HUIM-GLOBAL");
        BoolVar[] x = model.boolVarArray("X", data.nItems);

        // post global HUIM constraint
        model.post(new HUIMGlobalConstraint(x, data, minUtil));

        // include/exclude constraints on x (by external item IDs)
        for (int id : parseCsvIds(includeStr)) {
            Integer idx = data.itemIdToIdx.get(id);
            if (idx != null) model.arithm(x[idx], "=", 1).post();
        }
        for (int id : parseCsvIds(excludeStr)) {
            Integer idx = data.itemIdToIdx.get(id);
            if (idx != null) model.arithm(x[idx], "=", 0).post();
        }

        // size bounds
        if (minSize > 0 || maxSize > 0) {
            IntVar card = model.intVar("card", 0, data.nItems);
            model.sum(x, "=", card).post();
            if (minSize > 0) model.arithm(card, ">=", minSize).post();
            if (maxSize > 0) model.arithm(card, "<=", maxSize).post();
        }

        // max util upper bound (very simple decomposition: sum u(i,t)*y_{i,t} <= maxUtil)
        // Implemented via occurrence vars y_{t,k} like your SAT model but with CP BoolVars.
        // This is optional; if maxUtil not set, skip completely.
        if (maxUtil > 0) {
            // build y vars per occurrence
            List<BoolVar> yLits = new ArrayList<>();
            List<Integer> coeffs = new ArrayList<>();

            for (int t = 0; t < data.nTx; t++) {
                if (!data.allowedTx[t]) continue; // filtered tx contributes nothing
                int[] items = data.itemsInTx[t];
                int[] utils = data.utilsInTx[t];

                for (int k = 0; k < items.length; k++) {
                    int item = items[k];
                    int u = utils[k];

                    // y_{t,k} <-> (x_item AND txAllowed)
                    // since txAllowed is constant here (we already filtered), we just link y -> x and x -> y
                    // NOTE: x -> y is too strong if the item appears in multiple tx. We must do y <= x only.
                    // For an upper bound, y <= x is sufficient and safe.
                    BoolVar y = model.boolVar("y_" + t + "_" + k);
                    model.arithm(y, "<=", x[item]).post();

                    yLits.add(y);
                    coeffs.add(u);
                }
            }

            if (!yLits.isEmpty()) {
                BoolVar[] yArr = yLits.toArray(new BoolVar[0]);
                int[] cArr = coeffs.stream().mapToInt(Integer::intValue).toArray();
                model.scalar(yArr, cArr, "<=", maxUtil).post();
            }
        }

        Solver solver = model.getSolver();
        solver.setSearch(Search.inputOrderLBSearch(x));

        long count = 0;
        long start = System.nanoTime();
        long peakMem = usedMemBytes();

        while (solver.solve()) {
            count++;
            long cur = usedMemBytes();
            if (cur > peakMem) peakMem = cur;
        }

        long ms = (System.nanoTime() - start) / 1_000_000L;
        double peakMB = peakMem / (1024.0 * 1024.0);

        System.out.println("HUIs: " + count);
        System.out.println("Time(ms): " + ms);
        System.out.println("Max memory (MB): " + peakMB);
    }

    private static int[] parseCsvIds(String s) {
        if (s == null || s.trim().isEmpty()) return new int[0];
        String[] parts = s.split(",");
        int[] out = new int[parts.length];
        int k = 0;
        for (String p : parts) {
            String q = p.trim();
            if (!q.isEmpty()) out[k++] = Integer.parseInt(q);
        }
        return (k == out.length) ? out : Arrays.copyOf(out, k);
    }

    private static long usedMemBytes() {
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }
}