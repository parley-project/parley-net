/**
 * <PRE>
 * 
 * Copyright 1998-2026 <A href="http://bringardner.us/tony">Tony Bringardner</A>
 * 
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       <A href="http://www.apache.org/licenses/LICENSE-2.0">http://www.apache.org/licenses/LICENSE-2.0</A>
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 *  </PRE>
 *   
 *   
 *	@author Tony Bringardner   
 *
 *
 */
package us.bringardner.parley.net.server;

import java.io.IOException;
import java.net.Socket;
import java.util.Map;

import javax.net.ServerSocketFactory;
import javax.net.SocketFactory;
import javax.net.ssl.SSLContext;

import us.bringardner.parley.net.IConnectionFactory;
import us.bringardner.parley.net.IProcessor;
import us.bringardner.parley.net.IProcessorFactory;

/**
 * A thread-per-connection server: each connection is served by an {@link IProcessor} on its own
 * thread. What it shares with every Parley server (property prefix, port, life cycle and access
 * control) is in {@link AbstractNetServer}.
 *
 * @author Tony Bringardner
 */
public interface IServer {

	//  These were inherited from IBaseServer, which AbstractNetServer replaced. They stay here so
	//  IServer.AUTHENTICATION_PROVIDER_PROPERTY and the others still compile.
	String JMX_DOMAIN = AbstractNetServer.JMX_DOMAIN;
	String AUTHENTICATION_PROVIDER_PROPERTY = AbstractNetServer.AUTHENTICATION_PROVIDER_PROPERTY;
	String PROPERTY_MAX_IDLE_TIME = AbstractNetServer.PROPERTY_MAX_IDLE_TIME;


	public IProcessorFactory getProcessorFactory();
	public void setProcessorFactory(IProcessorFactory processorFactory);
	
	public void setConnectionFactory(IConnectionFactory connectionFactory) ;
	public IConnectionFactory getConnectionFactory();
	
	public IProcessor getProcessor() throws InstantiationException, IllegalAccessException;
	
	public void setServerSocketFactory(ServerSocketFactory factory);
	public ServerSocketFactory getServerSocketFactory() throws IOException;
			
	public void setAcceptTimeout(int milliSeconds);
	public int getAcceptTimeout();
		
	public Object getRuntimeValue(String name) ;
	public void setRuntimeValue(String name, Object value) ;
	public Object removeRuntimeValue(String name);
	public Map<String,Object> getRuntimeValues();
	public void removeClient(IProcessor processor);
	public Map<Socket, IProcessor> getActiveClients();
	
	/**
	 * @param channelSecure
	 * @return
	 */
	public SocketFactory getSocketFactory(boolean channelSecure);
	/**
	 * @param channelSecure
	 * @return
	 */
	public ServerSocketFactory getServerSocketFactory(boolean channelSecure);
	/**
	 * The TLS context for upgrading a connection (STARTTLS, AUTH TLS...). The name is the
	 * mechanism the client asked for; it does not select a different context, so all
	 * connections share one TLS session cache.
	 * @param sslOrTsl the mechanism the client asked for (TLS, SSL, ...) or null
	 * @return the server's TLS context
	 * @throws IOException if the mechanism is not supported or the context can't be created
	 */
	public SSLContext getSSLContext(String sslOrTsl) throws IOException;
	
	/**
	 * @param debug
	 */
	public void setDebug(boolean debug);
	
	public boolean isDebug();
	

	/**
	 * Start a thread that belongs to a session so the server manages it (thread kind, name,
	 * stopped with its session and with the server). See Server.startTask.
	 * The default just starts it, for servers that don't manage tasks.
	 */
	default void startTask(IProcessor owner, us.bringardner.parley.core.BaseThread task) {
		task.start();
	}

	/**
	 * Run a task once after a delay on the server's scheduler. See Server.schedule.
	 */
	default java.util.concurrent.ScheduledFuture<?> schedule(Runnable task, long delay, java.util.concurrent.TimeUnit unit) {
		throw new UnsupportedOperationException("This server has no scheduler");
	}

	/**
	 * Run a task periodically on the server's scheduler. See Server.scheduleAtFixedRate.
	 */
	default java.util.concurrent.ScheduledFuture<?> scheduleAtFixedRate(Runnable task, long initialDelay, long period, java.util.concurrent.TimeUnit unit) {
		throw new UnsupportedOperationException("This server has no scheduler");
	}
}
