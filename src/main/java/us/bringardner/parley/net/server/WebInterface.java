package us.bringardner.parley.net.server;

/**
 * The web page a server supplies for working with what it serves, and the requests that page makes. A server that has
 * one returns it from {@link ParleyServer#getWebInterface()}; a web application (parley-server-admin, say) shows it
 * without knowing anything about the server.
 * <p>
 * The page is a JavaScript module named {@value #SCRIPT}, which exports {@code mount(element, options)}; its styles,
 * if it has any, are {@value #STYLES}. {@code options.call(method, path, body)} reaches {@link #call} and gives a
 * promise of the parsed answer, so the page knows nothing of the host's URLs or sign in.
 * <p>
 * The interface trusts its caller: the host forwards a request only from someone allowed to manage the whole server.
 * The user's name is for the server's log.
 *
 * @since 2.0.1
 */
public interface WebInterface {

	/** The page's module */
	String SCRIPT = "page.js";
	/** The page's styles */
	String STYLES = "page.css";

	/**
	 * @param name a file of the page, such as {@value #SCRIPT}
	 * @return its bytes, or null if the page has no such file
	 */
	byte[] resource(String name);

	/**
	 * Answer a request from the page.
	 *
	 * @param method {@code GET} or {@code POST}
	 * @param path   what is asked for, starting with {@code /}; the server's own
	 * @param body   JSON text, or null
	 * @param user   who asks, for the log
	 * @return the answer as JSON text
	 * @throws IllegalArgumentException if the request can't be used; the message says why
	 * @throws IllegalStateException    if it can't be done now; the message says why
	 */
	String call(String method, String path, String body, String user);
}
