package etud.huim.global;

import org.chocosolver.solver.constraints.Constraint;
import org.chocosolver.solver.variables.BoolVar;

public final class HUIMGlobalConstraint extends Constraint {

    public HUIMGlobalConstraint(BoolVar[] x, HUIMData data, int minUtil) {
        super("HUIM_GLOBAL", new PropHUIMGlobal(x, data, minUtil, -1));
    }

    // maxUtil <= 0 means "no max utility bound"
    public HUIMGlobalConstraint(BoolVar[] x, HUIMData data, int minUtil, int maxUtil) {
        super("HUIM_GLOBAL", new PropHUIMGlobal(x, data, minUtil, maxUtil));
    }
}