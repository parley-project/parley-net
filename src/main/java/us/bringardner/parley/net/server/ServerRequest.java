package us.bringardner.parley.net.server;

import java.beans.ConstructorProperties;

/**
 * Something one server needs that it can't do itself, to be done by another server or by a person: a DNS record a mail
 * server needs, say. Whoever shows it (parley-server-admin, say) matches the label to a server that accepts it
 * ({@link ServerRequests#getAcceptedLabels()}) and passes the details on without reading them.
 *
 * @since 2.0.1
 */
public class ServerRequest {

	private final String id;
	private final String label;
	private final String summary;
	private final String details;

	/**
	 * @param id      names this request among those of the server that asks, the same each time it is listed
	 * @param label   the type of request, such as {@code dns.record}; what the details of each type hold is written down
	 *                by those that use it
	 * @param summary a sentence for the person who sees it
	 * @param details what a server that accepts the label needs, as text; null is the same as empty
	 */
	@ConstructorProperties({ "id", "label", "summary", "details" })
	public ServerRequest(String id, String label, String summary, String details) {
		if (id == null || id.isBlank() || label == null || label.isBlank()) {
			throw new IllegalArgumentException("A request needs an id and a label");
		}
		this.id = id;
		this.label = label;
		this.summary = summary == null ? "" : summary;
		this.details = details == null ? "" : details;
	}

	public String getId() {
		return id;
	}

	public String getLabel() {
		return label;
	}

	public String getSummary() {
		return summary;
	}

	public String getDetails() {
		return details;
	}

	@Override
	public String toString() {
		return label + " " + id;
	}
}
