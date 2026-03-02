package etud.huim;

import org.apache.commons.cli.*;
import org.sat4j.pb.IPBSolver;
import org.sat4j.pb.SolverFactory;
import org.sat4j.specs.*;
import org.sat4j.core.Vec;
import org.sat4j.core.VecInt;

import java.io.*;
import java.math.BigInteger;
import java.util.*;

/**
 * SAT/PB formulation of HUIM (constrained variant).
 *
 * Encoding (order-free, correct semantics):
 * - x_i: item selection (m variables)
 * - t_t: transaction active (n variables)
 * - y_{i,t}: occurrence active (one per item occurrence)
 *
 * Coverage (only implication is needed and safe):
 *   t_t -> for every item i not in transaction t: x_i = 0
 *   i.e., (-t_t OR -x_i) for missing items
 *
 * Link y_{i,t} <-> (x_i AND t_t) for each occurrence:
 *   y -> x_i
 *   y -> t_t
 *   (x_i AND t_t) -> y
 *
 * Utility PB:
 *   sum u(i,t) * y_{i,t} >= minUtil
 * and optional:
 *   sum u(i,t) * y_{i,t} <= maxUtil
 *
 * Size bounds:
 *   minSize <= sum x_i <= maxSize
 *
 * Include/exclude and TU filter as unit clauses.
 *
 * Enumeration: solve, output X, add blocking clause on all x_i.
 */
public class HUIM_SAT {

    // CLI
    private static String filePath;
    private static String outPath;
    private static int minUtil;
    private static String includeStr = null;
    private static String excludeStr = null;
    private static int minSize = 1;
    private static int maxSize = -1;
    private static int maxUtil = -1;
    private static int tuMin = Integer.MIN_VALUE;
    private static int tuMax = Integer.MAX_VALUE;

    // Parsed data
    private int nTx, nItems;
    private int[] idxToItemId;
    private Map<Integer,Integer> itemIdToIdx = new HashMap<>();

    private int[][] txItemIdx;   // internal indices
    private int[][] txUtils;     // aligned utilities
    private int[] TU;
    private boolean[] allowedTx;

    // SAT var mapping (sat4j vars are 1..nVars)
    private int[] xVar;          // size nItems
    private int[] tVar;          // size nTx
    private int[][] yVar;        // yVar[t][k] for k-th item in tx t (occurrence var id)

    // Remaining-utility style pruning precomputation
    private long[] ubItem;       // UB_i = sum of utilities of item i over allowed transactions

    private long peakMemBytes;

    public static void main(String[] args) throws Exception {

        Options o = new Options();
        o.addOption(Option.builder("f").longOpt("file").hasArg(true).required(true)
                .desc("Input dataset file").build());
        o.addOption(Option.builder("o").longOpt("output").hasArg(true).required(true)
                .desc("Output file to write HUIs (SPMF-like)").build());
        o.addOption(Option.builder("u").longOpt("minutil").hasArg(true).required(true)
                .desc("Minimum utility threshold").build());

        // user constraints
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

        // TU filter
        o.addOption(Option.builder().longOpt("tumin").hasArg(true).required(false)
                .desc("Only consider transactions with TU >= tumin").build());
        o.addOption(Option.builder().longOpt("tumax").hasArg(true).required(false)
                .desc("Only consider transactions with TU <= tumax").build());

        o.addOption("h", "help", false, "Help");

        CommandLine cmd;
        try {
            cmd = new DefaultParser().parse(o, args);
        } catch (ParseException pe) {
            new HelpFormatter().printHelp("huim-sat", o, true);
            throw pe;
        }

        if (cmd.hasOption("help")) {
            new HelpFormatter().printHelp("huim-sat", o, true);
            return;
        }

        filePath = cmd.getOptionValue("file");
        outPath  = cmd.getOptionValue("output");
        minUtil  = Integer.parseInt(cmd.getOptionValue("minutil"));

        if (cmd.hasOption("include")) includeStr = cmd.getOptionValue("include");
        if (cmd.hasOption("exclude")) excludeStr = cmd.getOptionValue("exclude");
        if (cmd.hasOption("minsize")) minSize = Integer.parseInt(cmd.getOptionValue("minsize"));
        if (cmd.hasOption("maxsize")) maxSize = Integer.parseInt(cmd.getOptionValue("maxsize"));
        if (cmd.hasOption("maxutil")) maxUtil = Integer.parseInt(cmd.getOptionValue("maxutil"));
        if (cmd.hasOption("tumin")) tuMin = Integer.parseInt(cmd.getOptionValue("tumin"));
        if (cmd.hasOption("tumax")) tuMax = Integer.parseInt(cmd.getOptionValue("tumax"));

        HUIM_SAT s = new HUIM_SAT();
        s.loadFile(filePath);
        s.solveAll(outPath);
    }

    /* ================= LOAD ================= */

    private void loadFile(String path) throws IOException {

        List<int[]> rawItems = new ArrayList<>();
        List<int[]> rawUtils = new ArrayList<>();
        List<Integer> rawTU = new ArrayList<>();
        Set<Integer> itemSet = new HashSet<>();

        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("%")) continue;

                String[] p = line.split(":");
                int[] items = parseInts(p[0]);
                int tu = Integer.parseInt(p[1].trim());
                int[] utils = parseInts(p[2]);

                rawItems.add(items);
                rawUtils.add(utils);
                rawTU.add(tu);

                for (int it : items) itemSet.add(it);
            }
        }

        List<Integer> sorted = new ArrayList<>(itemSet);
        Collections.sort(sorted);

        nItems = sorted.size();
        idxToItemId = new int[nItems];
        for (int i = 0; i < nItems; i++) {
            idxToItemId[i] = sorted.get(i);
            itemIdToIdx.put(sorted.get(i), i);
        }

        nTx = rawItems.size();
        TU = new int[nTx];
        allowedTx = new boolean[nTx];

        txItemIdx = new int[nTx][];
        txUtils = new int[nTx][];

        for (int t = 0; t < nTx; t++) {
            TU[t] = rawTU.get(t);
            allowedTx[t] = (TU[t] >= tuMin && TU[t] <= tuMax);

            int[] items = rawItems.get(t);
            int[] utils = rawUtils.get(t);

            int[] idx = new int[items.length];
            for (int k = 0; k < items.length; k++) {
                idx[k] = itemIdToIdx.get(items[k]);
            }

            txItemIdx[t] = idx;
            txUtils[t] = utils;
        }

        // Precompute UB_i for pruning (over allowed transactions only)
        computeItemUpperBounds();
    }

    private void computeItemUpperBounds() {
        ubItem = new long[nItems];
        Arrays.fill(ubItem, 0L);

        for (int t = 0; t < nTx; t++) {
            if (!allowedTx[t]) continue; // consistent with forcing t_t=0 later
            int[] items = txItemIdx[t];
            int[] utils = txUtils[t];
            for (int k = 0; k < items.length; k++) {
                ubItem[items[k]] += utils[k];
            }
        }
    }

    private int[] parseInts(String s) {
        String[] t = s.trim().split("\\s+");
        int[] r = new int[t.length];
        for (int i = 0; i < t.length; i++) r[i] = Integer.parseInt(t[i]);
        return r;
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

    /* ================= SAT BUILD + ENUM ================= */

    private void solveAll(String outputFile) throws Exception {

        ensureParentDir(outputFile);

        long startNs = System.nanoTime();
        peakMemBytes = usedMemBytes();

        IPBSolver solver = SolverFactory.newDefault();

        // 20 minutes timeout (sat4j expects seconds)
        solver.setTimeout(20 * 60);

        // 1) allocate SAT variables
        allocateVars(solver);

        // 2) post constraints
        postUserConstraints(solver);
        postCoverageImplication(solver);
        postYLinking(solver);
        postUtilityPB(solver);
        postSizeBounds(solver);

        // 2bis) remaining-utility style pruning (sound, redundant)
        postRemainingUtilityPruning(solver);

        // 3) enumerate solutions by blocking x assignment
        long count = 0;

        try (BufferedWriter bw = new BufferedWriter(new FileWriter(outputFile))) {

            while (solver.isSatisfiable()) {

                count++;
                IProblem p = solver;

                boolean[] xAssign = new boolean[nItems];
                for (int i = 0; i < nItems; i++) {
                    xAssign[i] = p.model(xVar[i]);
                }

                long util = computeUtilityFromModel(p);

                bw.write(formatItemsetLine(xAssign, util));
                bw.newLine();

                long cur = usedMemBytes();
                if (cur > peakMemBytes) peakMemBytes = cur;

                addBlockingClause(solver, xAssign);
            }
        } catch (TimeoutException te) {
            // sat4j throws TimeoutException when solver timeout is reached
            System.out.println("Timeout reached (20 minutes). Stopping enumeration.");
        }

        long timeMs = (System.nanoTime() - startNs) / 1_000_000L;
        double peakMemMB = peakMemBytes / (1024.0 * 1024.0);

        System.out.println("High utility itemsets count: " + count);
        System.out.println("Total time ~: " + timeMs + " ms");
        System.out.println("Max memory: " + peakMemMB + " MB");
    }

    private void allocateVars(IPBSolver solver) throws ContradictionException {
        int occCount = 0;
        for (int t = 0; t < nTx; t++) occCount += txItemIdx[t].length;

        int nVars = nItems + nTx + occCount;
        solver.newVar(nVars);

        xVar = new int[nItems];
        tVar = new int[nTx];
        yVar = new int[nTx][];

        int v = 1;
        for (int i = 0; i < nItems; i++) xVar[i] = v++;
        for (int t = 0; t < nTx; t++) tVar[t] = v++;

        for (int t = 0; t < nTx; t++) {
            int len = txItemIdx[t].length;
            yVar[t] = new int[len];
            for (int k = 0; k < len; k++) yVar[t][k] = v++;
        }
    }

    private void postUserConstraints(IPBSolver solver) throws ContradictionException {

        for (int id : parseCsvIds(includeStr)) {
            Integer idx = itemIdToIdx.get(id);
            if (idx != null) {
                solver.addClause(new VecInt(new int[]{ xVar[idx] }));
            }
        }

        for (int id : parseCsvIds(excludeStr)) {
            Integer idx = itemIdToIdx.get(id);
            if (idx != null) {
                solver.addClause(new VecInt(new int[]{ -xVar[idx] }));
            }
        }

        for (int t = 0; t < nTx; t++) {
            if (!allowedTx[t]) {
                solver.addClause(new VecInt(new int[]{ -tVar[t] }));
            }
        }
    }

    private void postCoverageImplication(IPBSolver solver) throws ContradictionException {

        boolean[] inTx = new boolean[nItems];

        for (int t = 0; t < nTx; t++) {

            Arrays.fill(inTx, false);
            for (int it : txItemIdx[t]) inTx[it] = true;

            int tt = tVar[t];

            for (int i = 0; i < nItems; i++) {
                if (!inTx[i]) {
                    solver.addClause(new VecInt(new int[]{ -tt, -xVar[i] }));
                }
            }
        }
    }

    private void postYLinking(IPBSolver solver) throws ContradictionException {

        for (int t = 0; t < nTx; t++) {
            int tt = tVar[t];
            int[] items = txItemIdx[t];
            int[] y = yVar[t];

            for (int k = 0; k < items.length; k++) {
                int xi = xVar[items[k]];
                int ytk = y[k];

                solver.addClause(new VecInt(new int[]{ -ytk, xi }));       // y -> x
                solver.addClause(new VecInt(new int[]{ -ytk, tt }));       // y -> t
                solver.addClause(new VecInt(new int[]{ ytk, -xi, -tt }));  // (x & t) -> y
            }
        }
    }

    private void postUtilityPB(IPBSolver solver) throws ContradictionException {

        VecInt lits = new VecInt();
        Vec<BigInteger> coeffs = new Vec<>();

        for (int t = 0; t < nTx; t++) {
            int[] utils = txUtils[t];
            int[] y = yVar[t];
            for (int k = 0; k < y.length; k++) {
                lits.push(y[k]);
                coeffs.push(BigInteger.valueOf(utils[k]));
            }
        }

        solver.addAtLeast(lits, coeffs, BigInteger.valueOf(minUtil));

        if (maxUtil > 0) {
            solver.addAtMost(lits, coeffs, BigInteger.valueOf(maxUtil));
        }
    }

    private void postSizeBounds(IPBSolver solver) throws ContradictionException {

        int min = Math.max(1, minSize);
        int max = (maxSize > 0) ? maxSize : nItems;

        VecInt xs = new VecInt();
        for (int i = 0; i < nItems; i++) xs.push(xVar[i]);

        solver.addAtLeast(xs, min);
        solver.addAtMost(xs, max);
    }

    /**
     * Remaining-utility style pruning (sound, redundant):
     *
     *   U(X) + sum_i UB_i * (1 - x_i) >= minUtil
     *
     * In SAT4J PB, (1 - x_i) is the literal (¬x_i), i.e., -xVar[i].
     *
     * This can prune early when many x_i become fixed to 1 during search.
     * It never removes any actual HUIM solution.
     */
    private void postRemainingUtilityPruning(IPBSolver solver) throws ContradictionException {

        VecInt lits = new VecInt();
        Vec<BigInteger> coeffs = new Vec<>();

        // U(X) part: sum u * y
        for (int t = 0; t < nTx; t++) {
            int[] utils = txUtils[t];
            int[] y = yVar[t];
            for (int k = 0; k < y.length; k++) {
                lits.push(y[k]);
                coeffs.push(BigInteger.valueOf(utils[k]));
            }
        }

        // Remaining UB part: sum UB_i * (¬x_i)
        for (int i = 0; i < nItems; i++) {
            long ub = ubItem[i];
            if (ub <= 0) continue;
            lits.push(-xVar[i]); // ¬x_i contributes UB_i when x_i = 0
            coeffs.push(BigInteger.valueOf(ub));
        }

        solver.addAtLeast(lits, coeffs, BigInteger.valueOf(minUtil));
    }

    private long computeUtilityFromModel(IProblem p) {
        long sum = 0L;
        for (int t = 0; t < nTx; t++) {
            int[] utils = txUtils[t];
            int[] y = yVar[t];
            for (int k = 0; k < y.length; k++) {
                if (p.model(y[k])) sum += utils[k];
            }
        }
        return sum;
    }

    private String formatItemsetLine(boolean[] xAssign, long util) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (int i = 0; i < nItems; i++) {
            if (xAssign[i]) {
                if (!first) sb.append(' ');
                sb.append(idxToItemId[i]);
                first = false;
            }
        }
        sb.append(" #UTIL: ").append(util);
        return sb.toString();
    }

    private void addBlockingClause(IPBSolver solver, boolean[] xAssign) throws ContradictionException {
        int[] clause = new int[nItems];
        for (int i = 0; i < nItems; i++) {
            clause[i] = xAssign[i] ? -xVar[i] : xVar[i];
        }
        solver.addClause(new VecInt(clause));
    }

    private void ensureParentDir(String outputFile) throws IOException {
        File outF = new File(outputFile);
        File parent = outF.getParentFile();
        if (parent != null && !parent.exists()) {
            if (!parent.mkdirs()) throw new IOException("Cannot create output directory: " + parent);
        }
    }

    private static long usedMemBytes() {
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }
}