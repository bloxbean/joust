package org.julclang.state.processor;

/**
 * A contract's key: its binary name, {@code <package>.<Name>}, or {@code <Name>} in the default package (issue #250
 * V401). The one helper every map of contracts by name uses (the processor's Aiken backend and the toolchain's), so that
 * a contract is never looked up under another key than it was registered with. (Not on {@link AikenContracts}, which
 * has no public static method returning a String but its two description routes: #242 r6, C65.)
 */
public final class ContractKey {
    private ContractKey() {
    }

    public static String of(String packageName, String name) {
        return packageName == null || packageName.isEmpty() ? name : packageName + "." + name;
    }
}
