package etud.huim.global;

import java.io.*;
import java.util.*;

/**
 * Loads an HUIM dataset in SPMF format:
 *   items : TU : utils
 *
 * Stores:
 *  - itemsInTx[tid] : item indices in transaction
 *  - utilsInTx[tid] : utility aligned with itemsInTx
 *  - itemTids[i], itemUtils[i] : vertical representation (allowed transactions only)
 *  - allowedTx[tid] : transaction filter (TU range)
 */
public final class HUIMData {

    public final int nItems;
    public final int nTx;

    public final int[] idxToItemId;
    public final Map<Integer, Integer> itemIdToIdx;

    public final int[][] itemsInTx;
    public final int[][] utilsInTx;

    public final int[] TU;
    public final boolean[] allowedTx;

    public final int[] supp;
    public final int[][] itemTids;
    public final int[][] itemUtils;

    private HUIMData(
            int nItems,
            int nTx,
            int[] idxToItemId,
            Map<Integer, Integer> itemIdToIdx,
            int[][] itemsInTx,
            int[][] utilsInTx,
            int[] TU,
            boolean[] allowedTx,
            int[] supp,
            int[][] itemTids,
            int[][] itemUtils
    ) {
        this.nItems = nItems;
        this.nTx = nTx;
        this.idxToItemId = idxToItemId;
        this.itemIdToIdx = itemIdToIdx;
        this.itemsInTx = itemsInTx;
        this.utilsInTx = utilsInTx;
        this.TU = TU;
        this.allowedTx = allowedTx;
        this.supp = supp;
        this.itemTids = itemTids;
        this.itemUtils = itemUtils;
    }

    public static HUIMData loadFromFile(String path) throws IOException {
        // default: keep all transactions
        return loadFromFile(path, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    public static HUIMData loadFromFile(String path, int tuMin, int tuMax) throws IOException {

        // raw transactions (external ids)
        List<int[]> rawItems = new ArrayList<>();
        List<int[]> rawUtils = new ArrayList<>();
        List<Integer> rawTU = new ArrayList<>();
        Set<Integer> universe = new HashSet<>();

        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("%")) continue;

                String[] p = line.split(":");
                if (p.length < 3) throw new IOException("Bad line (expected items:TU:utils): " + line);

                int[] items = parseInts(p[0]);
                int tu = Integer.parseInt(p[1].trim());
                int[] utils = parseInts(p[2]);

                if (items.length != utils.length) {
                    throw new IOException("Items/utils length mismatch: " + line);
                }

                rawItems.add(items);
                rawUtils.add(utils);
                rawTU.add(tu);
                for (int it : items) universe.add(it);
            }
        }

        // map external item ids -> 0..nItems-1
        List<Integer> sorted = new ArrayList<>(universe);
        Collections.sort(sorted);

        int nItems = sorted.size();
        int[] idxToItemId = new int[nItems];
        Map<Integer, Integer> itemIdToIdx = new HashMap<>(nItems * 2);

        for (int i = 0; i < nItems; i++) {
            int id = sorted.get(i);
            idxToItemId[i] = id;
            itemIdToIdx.put(id, i);
        }

        int nTx = rawItems.size();
        int[][] itemsInTx = new int[nTx][];
        int[][] utilsInTx = new int[nTx][];
        int[] TU = new int[nTx];
        boolean[] allowedTx = new boolean[nTx];

        int[] supp = new int[nItems];

        for (int t = 0; t < nTx; t++) {
            TU[t] = rawTU.get(t);
            allowedTx[t] = (TU[t] >= tuMin && TU[t] <= tuMax);

            int[] extItems = rawItems.get(t);
            int[] extUtils = rawUtils.get(t);

            int[] idxItems = new int[extItems.length];
            for (int k = 0; k < extItems.length; k++) {
                int idx = itemIdToIdx.get(extItems[k]);
                idxItems[k] = idx;

                // support computed on allowed transactions only (saves memory later)
                if (allowedTx[t]) supp[idx]++;
            }

            itemsInTx[t] = idxItems;
            utilsInTx[t] = extUtils;
        }

        // build vertical lists (allowed transactions only)
        @SuppressWarnings("unchecked")
        ArrayList<Integer>[] tidsL = new ArrayList[nItems];
        @SuppressWarnings("unchecked")
        ArrayList<Integer>[] utilsL = new ArrayList[nItems];

        for (int i = 0; i < nItems; i++) {
            tidsL[i] = new ArrayList<>(supp[i]);
            utilsL[i] = new ArrayList<>(supp[i]);
        }

        for (int t = 0; t < nTx; t++) {
            if (!allowedTx[t]) continue;

            int[] it = itemsInTx[t];
            int[] ut = utilsInTx[t];
            for (int k = 0; k < it.length; k++) {
                int item = it[k];
                tidsL[item].add(t);
                utilsL[item].add(ut[k]);
            }
        }

        int[][] itemTids = new int[nItems][];
        int[][] itemUtils = new int[nItems][];

        for (int i = 0; i < nItems; i++) {
            int sz = tidsL[i].size();
            itemTids[i] = new int[sz];
            itemUtils[i] = new int[sz];
            for (int k = 0; k < sz; k++) {
                itemTids[i][k] = tidsL[i].get(k);
                itemUtils[i][k] = utilsL[i].get(k);
            }
        }

        return new HUIMData(
                nItems, nTx,
                idxToItemId, itemIdToIdx,
                itemsInTx, utilsInTx,
                TU, allowedTx,
                supp, itemTids, itemUtils
        );
    }

    private static int[] parseInts(String s) {
        String[] t = s.trim().split("\\s+");
        int[] r = new int[t.length];
        for (int i = 0; i < t.length; i++) r[i] = Integer.parseInt(t[i]);
        return r;
    }
}