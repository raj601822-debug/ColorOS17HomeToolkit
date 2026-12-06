package io.github.c17hometoolkit;

public final class NiagaraCompatPolicyTest {
    public static void main(String[] args) {
        check(true, NiagaraCompatPolicy.matchesTargetRuntime("PJZ110", 37));
        check(false, NiagaraCompatPolicy.matchesTargetRuntime("PJZ110", 36));
        check(false, NiagaraCompatPolicy.matchesTargetRuntime("OTHER", 37));
        check(false, NiagaraCompatPolicy.matchesTargetRuntime(null, 37));
        check(true, NiagaraCompatPolicy.isNiagaraPackage("bitpit.launcher"));
        check(false, NiagaraCompatPolicy.isNiagaraPackage("com.android.launcher"));
        check(false, NiagaraCompatPolicy.isNiagaraPackage(null));
        System.out.println("NiagaraCompatPolicy tests passed");
    }

    private static void check(boolean expected, boolean actual) {
        if (expected != actual) throw new AssertionError("expected " + expected + ", got " + actual);
    }
}
