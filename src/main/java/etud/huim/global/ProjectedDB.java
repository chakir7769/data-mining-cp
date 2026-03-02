package etud.huim.global;

import java.util.Arrays;

/**
 * Sorted set of tids representing T(S).
 * All operations keep only allowed transactions.
 */
public final class ProjectedDB {

    private int[] tids;
    private int size;

    public ProjectedDB(int capacity) {
        this.tids = new int[Math.max(1, capacity)];
        this.size = 0;
    }

    public int size() { return size; }

    public int tidAt(int i) { return tids[i]; }

    public void initAllAllowed(boolean[] allowedTx) {
        ensureCapacity(allowedTx.length);
        size = 0;
        for (int t = 0; t < allowedTx.length; t++) {
            if (allowedTx[t]) tids[size++] = t;
        }
    }

    public void initFromItem(HUIMData data, int item) {
        int[] itTids = data.itemTids[item];
        ensureCapacity(itTids.length);
        size = 0;
        for (int k = 0; k < itTids.length; k++) {
            int tid = itTids[k];
            if (data.allowedTx[tid]) tids[size++] = tid;
        }
    }

    public void intersectWithItem(HUIMData data, int item) {
        int[] b = data.itemTids[item];
        if (size == 0 || b.length == 0) { size = 0; return; }

        int[] a = this.tids;
        int asz = this.size;

        int i = 0, j = 0, out = 0;
        while (i < asz && j < b.length) {
            int ta = a[i];
            int tb = b[j];
            if (ta == tb) {
                if (data.allowedTx[ta]) a[out++] = ta;
                i++; j++;
            } else if (ta < tb) {
                i++;
            } else {
                j++;
            }
        }
        this.size = out;
    }

    public ProjectedDB copy() {
        ProjectedDB c = new ProjectedDB(size);
        c.tids = Arrays.copyOf(this.tids, this.size);
        c.size = this.size;
        return c;
    }

    private void ensureCapacity(int cap) {
        if (tids.length < cap) tids = Arrays.copyOf(tids, cap);
    }
}