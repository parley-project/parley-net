package us.bringardner.parley.net.nio;

import us.bringardner.parley.core.hub.Hub;
import us.bringardner.parley.core.hub.HubOwner;
import us.bringardner.parley.core.hub.HubProvider;

/** Offers the channel hub through ServiceLoader. Its priority is above the in-memory hub's, so {@code Hubs.create(owner)} gives this one. */
public class ChannelHubProvider implements HubProvider {

	public static final String NAME = "channel";

	@Override
	public String getName() {
		return NAME;
	}

	@Override
	public int getPriority() {
		return 100;
	}

	@Override
	public Hub create(HubOwner owner) {
		return new ChannelHub(owner);
	}
}
