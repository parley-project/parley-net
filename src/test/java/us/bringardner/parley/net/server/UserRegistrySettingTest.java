package us.bringardner.parley.net.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.BaseObject;

/** The user registry class is a setting of the server, kept on the server. No server is started. */
public class UserRegistrySettingTest {

	private static final String NAME = "urs.authenticationProvider";

	@AfterEach
	public void clear() {
		System.clearProperty(NAME);
		BaseObject.clearSettings();
	}

	@Test
	public void loadSettingsGivesTheClassToTheServer() {
		System.setProperty(NAME, PropertiesUserRegistry.class.getName());
		ParleyServer s = new ParleyServer(0, "urs");
		s.loadSettings();
		System.clearProperty(NAME);
		assertEquals(PropertiesUserRegistry.class.getName(), s.getUserRegistryClassName());
		assertInstanceOf(PropertiesUserRegistry.class, s.getUserRegistry());
		s.setUserRegistryClassName(null);
		assertNull(s.getUserRegistry(), "the registry made from the old class is forgotten");
	}
}
