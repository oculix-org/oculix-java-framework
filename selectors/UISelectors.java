package com.oculix.framework.selectors;

import org.sikuli.script.Pattern;

/**
 * Example selectors for a generic web-app test suite.
 * <p>
 * Subclass {@link BaseSelector}, declare one {@code static final} per
 * reference image (or per "image family" if you want versioning), and
 * organize your PNGs on disk however you like under
 * {@code $oculix.screens.dir/} — the recursive walk finds them.
 *
 * <h2>Two ways to declare a selector</h2>
 *
 * <p><b>1. Single image</b> — one PNG, one path. Simplest. Use when the
 * element's appearance is stable across releases:
 * <pre>
 *   public static final String LOGIN_USERNAME = resolve("login_username.png");
 *   // later:
 *   click(LOGIN_USERNAME);
 * </pre>
 *
 * <p><b>2. Versioned family</b> — N variants of the same element, automatic
 * fallback to the most recent that matches on screen. Use when the UI drifts
 * over releases and you want to keep older captures as safety net:
 * <pre>
 *   public static final Pattern[] LOGIN_SUBMIT = resolveAsPatterns("login_submit", 0.85);
 *   // disk:
 *   //   screens/login/login_submit.png        <- v1, kept as fallback
 *   //   screens/login/login_submit_v2.png     <- v2, after the redesign
 *   //   screens/login/login_submit_dark.png   <- dark-mode variant
 *   // later:
 *   region.findAny(LOGIN_SUBMIT);  // SikuliX tries each variant, returns first match
 * </pre>
 *
 * <h2>Replace these examples with your own</h2>
 *
 * <p>The constants below are placeholders. Delete what you don't use, add
 * your own. Or split this class into one {@code *Selectors} per page object.
 */
public class UISelectors extends BaseSelector {

	/** SikuliX similarity threshold used for versioned variants here. Tune per project. */
	private static final double DEFAULT_SIMILARITY = 0.85;

	// ─── Login page ──────────────────────────────────────────────────────────

	public static final String LOGIN_USERNAME_FIELD = resolve("login_username_field.png");
	public static final String LOGIN_PASSWORD_FIELD = resolve("login_password_field.png");

	/** Versioned — the submit button has shipped 3 redesigns this year. */
	public static final Pattern[] LOGIN_SUBMIT = resolveAsPatterns("login_submit", DEFAULT_SIMILARITY);

	public static final String LOGIN_FORGOT_PASSWORD_LINK = resolve("login_forgot_password.png");

	// ─── Home / dashboard ────────────────────────────────────────────────────

	public static final String HOMEPAGE_LOGO    = resolve("homepage_logo.png");
	public static final String HOMEPAGE_AVATAR  = resolve("homepage_avatar.png");
	public static final String HOMEPAGE_SIDEBAR = resolve("homepage_sidebar.png");

	/** Notification badge changes color and size between themes. */
	public static final Pattern[] HOMEPAGE_NOTIFICATION_BADGE =
			resolveAsPatterns("homepage_notification_badge", DEFAULT_SIMILARITY);

	// ─── Checkout flow ───────────────────────────────────────────────────────

	public static final String CHECKOUT_CART_ICON   = resolve("checkout_cart_icon.png");
	public static final String CHECKOUT_TOTAL_FIELD = resolve("checkout_total_field.png");

	/** Pay button — the marketing team A/B tests it constantly. */
	public static final Pattern[] CHECKOUT_PAY_BUTTON =
			resolveAsPatterns("checkout_pay_button", DEFAULT_SIMILARITY);

	public static final String CHECKOUT_ORDER_CONFIRMATION = resolve("checkout_order_confirmation.png");

	// ─── Generic popups / modals ─────────────────────────────────────────────

	public static final String POPUP_OK_BUTTON     = resolve("popup_ok_button.png");
	public static final String POPUP_CANCEL_BUTTON = resolve("popup_cancel_button.png");
	public static final String POPUP_CLOSE_CROSS   = resolve("popup_close_cross.png");

	/** "Are you sure?" popups — sometimes Yes/No, sometimes OK/Cancel. */
	public static final Pattern[] POPUP_CONFIRM_AFFIRMATIVE =
			resolveAsPatterns("popup_confirm_affirmative", DEFAULT_SIMILARITY);
}
