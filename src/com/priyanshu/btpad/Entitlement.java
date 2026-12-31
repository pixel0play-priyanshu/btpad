package com.priyanshu.btpad;

/**
 * Monetisation model (v3.4, five-AI consensus): core BTPad is free
 * forever, offline, ad-free — no AdMob, no INTERNET permission, no
 * daily-ad gate. Revenue = one-time Pro unlock + voluntary tip jar,
 * both via Play Billing at launch.
 *
 * TODO(Play launch): add Play Billing Library, create products below in
 * Play Console, query/acknowledge purchases, and ONLY then set
 * prefs.proUnlocked from a verified purchase. This build ships the UI +
 * local entitlement gate stub-ready: no purchase can be made or faked
 * here, and existing free features are not hard-gated until Billing is
 * live (locking users out with no way to buy would be broken).
 */
final class Entitlement {
    static final String PRODUCT_PRO = "btpad_pro";          // ₹99 / $2.99 one-time
    static final String[] TIP_PRODUCTS = {"tip_49", "tip_99", "tip_199"};
    static final String[] TIP_LABELS = {"₹49", "₹99", "₹199"};
    static final String PRO_PRICE = "₹99 / $2.99 one-time";

    private Entitlement() {}

    static boolean isPro(Prefs prefs) { return prefs.proUnlocked; }

    /** Never sell Pro on a phone whose firmware blocks HID. */
    static boolean canSell(Compat.Result compat) {
        return compat != null && compat.verdict == Compat.Verdict.SUPPORTED;
    }

    /** Gate for Pro extras (macros, presenter extras, >2 saved hosts,
     *  themes). Returns true if the feature may run. */
    static boolean requirePro(Prefs prefs) { return isPro(prefs); }
}
