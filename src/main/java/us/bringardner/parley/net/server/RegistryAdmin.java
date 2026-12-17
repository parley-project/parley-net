package us.bringardner.parley.net.server;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingType;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.UserRegistry;

/**
 * What the manager knows about the user registry it was given: who the caller is, which domain is the <em>primary</em>
 * one (the only domain whose administrators may sign in to the administration page), and which of the registry's settings
 * are in force, so a page can tell whether its own settings are the ones the process runs with. The registry itself is
 * chosen by the settings, as everywhere in Parley ({@code parley.iam.registry} and its own settings); nothing here changes it.
 *
 * @since 2.0.1
 */
final class RegistryAdmin {

	private static final System.Logger LOG = System.getLogger(RegistryAdmin.class.getName());

	/** the attribute of a domain that marks the primary domain, set once for the first administrator's domain */
	static final String PRIMARY = "primary";

	private RegistryAdmin() {
	}

	/**
	 * The settings of the registry in use as the process runs with them, by their full names: only the ones the registry
	 * describes, and never a secret (a password), so the answer can be shown and compared.
	 */
	static Map<String, String> values(UserRegistry registry) {
		Map<String, String> ret = new LinkedHashMap<>();
		if (registry == null) {
			return ret;
		}
		String type = System.getProperty(UserRegistry.PROPERTY_REGISTRY);
		if (type != null && !type.trim().isEmpty()) {
			ret.put(UserRegistry.PROPERTY_REGISTRY, type.trim());
		}
		for (SettingDescriptor d : registry.getSettingDescriptors()) {
			if (d.getType() == SettingType.SECRET) {
				continue;
			}
			String v = System.getProperty(d.getKey());
			if (v != null && !v.trim().isEmpty()) {
				ret.put(d.getKey(), v.trim());
			}
		}
		return ret;
	}

	// ---- who is calling, and the primary domain ----

	/** @return the name of the user the JMX call is for, or null when it is not a signed-in call */
	static String caller() {
		javax.security.auth.Subject subject = null;
		try {
			subject = (javax.security.auth.Subject) javax.security.auth.Subject.class.getMethod("current").invoke(null);
		} catch (ReflectiveOperationException e) {
			// before Java 18
		}
		if (subject == null) {
			subject = legacySubject();
		}
		if (subject != null) {
			for (javax.management.remote.JMXPrincipal p : subject.getPrincipals(javax.management.remote.JMXPrincipal.class)) {
				return p.getName();
			}
		}
		return null;
	}

	@SuppressWarnings({ "deprecation", "removal" })
	private static javax.security.auth.Subject legacySubject() {
		try {
			return javax.security.auth.Subject.getSubject(java.security.AccessController.getContext());
		} catch (RuntimeException e) {
			return null;
		}
	}

	/** @return the name of the domain that has the primary attribute, or null when none has it */
	static String primaryDomainOf(UserRegistry registry) {
		try {
			for (ParleyPrincipal p : registry.findDomains()) {
				if ("true".equalsIgnoreCase(String.valueOf(p.getAttribute(PRIMARY)))) {
					return p.getName();
				}
			}
		} catch (IOException | RuntimeException e) {
			LOG.log(System.Logger.Level.WARNING, "Can't tell the primary domain: " + e);
		}
		return null;
	}

	/** @return true if the user is an administrator (turned on, holds the admin permission) of the primary domain */
	static boolean isPrimaryDomainAdministrator(UserRegistry registry, String user) {
		if (registry == null || user == null) {
			return false;
		}
		String primary = primaryDomainOf(registry);
		int at = user.lastIndexOf('@');
		if (primary == null || at < 0 || !user.substring(at + 1).equalsIgnoreCase(primary)) {
			return false;
		}
		try {
			for (ParleyPrincipal p : registry.findPrincipals(user, UserRegistry.Kind.USER, 0)) {
				if (p.getName().equalsIgnoreCase(user)) {
					return ServerManager.isAdministrator(registry, p);
				}
			}
		} catch (IOException | RuntimeException e) {
			return false;
		}
		return false;
	}
}
