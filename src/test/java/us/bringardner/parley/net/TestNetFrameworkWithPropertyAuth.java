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
package us.bringardner.parley.net;

import us.bringardner.parley.net.server.AbstractNetServer;
import java.io.IOException;
import java.net.Socket;
import java.util.HashMap;
import java.util.Map;

import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.ParleyPermission;
import us.bringardner.parley.iam.credential.PasswordCredential;
import us.bringardner.parley.iam.permission.BasicParleyPermission;
import us.bringardner.parley.net.client.CommandClient;
import us.bringardner.parley.net.client.ICommandResponse;
import us.bringardner.parley.net.server.AbstractCommandProcessor;
import us.bringardner.parley.net.server.ICommand;
import us.bringardner.parley.net.server.ICommandFactory;
import us.bringardner.parley.net.server.ICommandProcessor;
import us.bringardner.parley.net.server.IRequestContext;
import us.bringardner.parley.net.server.IServer;
import us.bringardner.parley.net.server.PropertiesUserRegistry;
import us.bringardner.parley.net.server.Server;

public class TestNetFrameworkWithPropertyAuth {

	public static final String ECHO_COMMAND = "Echo";
	public static final String LOGING_COMMAND = "Login";

	public static Map<String,ICommand> commands = new HashMap<>();
	
	
	static {
		commands.put(LOGING_COMMAND, new ICommand() {
			
			private static final long serialVersionUID = 1L;
			
			@Override
			public boolean requiresAuthorization() {			
				return false;
			}

			@Override
			public ParleyPermission getPermission() {
				return new BasicParleyPermission(LOGING_COMMAND, null);
			}
			
			@Override
			public String getName() {				
				return LOGING_COMMAND;
			}
			
			@Override
			public void execute(ICommandProcessor processor, IRequestContext context) throws IOException {
				if( !context.hasNext()) {
					processor.reply(REPLY_500_GENERIC_ERROR,"Not enough parameters");
					return;
				}
				String user = context.getNextToken();
				if( !context.hasNext()) {
					processor.reply(REPLY_500_GENERIC_ERROR,"Not enough parameters");
					return;
				}
				String password = context.getNextToken();
				
				AuthenticationResult result = processor.authenticate(
						new PasswordCredential(user, password.toCharArray(), processor.getRequester()));
				if( result.getStatus() != AuthenticationResult.Status.AUTHENTICATED ) {
					processor.reply(REPLY_400_GENERIC_TEMPORARY_ERROR,"User not identified");
					processor.logout();
				} else {
					processor.reply(REPLY_200_GENERIC_OK,"Ok");
				}
				
			}
		});
		commands.put(ECHO_COMMAND, new ICommand() {
			
			private static final long serialVersionUID = 1L;

			@Override
			public ParleyPermission getPermission() {
				return new BasicParleyPermission(ECHO_COMMAND, null);
			}
			
			@Override
			public String getName() {
				
				return ECHO_COMMAND;
			}
			
			@Override
			public void execute(ICommandProcessor processor, IRequestContext context) throws IOException {
				//  Get the values and return them
				String text = context.getRemainingTokens();
				processor.reply(REPLY_200_GENERIC_OK, text);										
			}
	
		
		});
	}
	
	
	@AfterEach
	public void clearProperties() {
		// System properties are JVM wide, don't leak them into other tests
		System.clearProperty("EchoServer."+AbstractNetServer.AUTHENTICATION_PROVIDER_PROPERTY);
		System.clearProperty("EchoServer.user0");
	}

	@Test
	public void testEchoServer() throws IOException {

		// 0 = any free port, so tests don't collide with each other or other programs
		int port = 0;
		String serverName = "EchoServer";
		System.setProperty(serverName+"."+AbstractNetServer.AUTHENTICATION_PROVIDER_PROPERTY, PropertiesUserRegistry.class.getCanonicalName());
		System.setProperty(serverName+".user0", "echoUser,password,"+ECHO_COMMAND);
		
		/**
		 * Create a simple server that will echo all commands back to the client.
		 */
		Server svr = new Server(port,serverName) ;
		
		svr.setConnectionFactory(new IConnectionFactory() {

			public IConnection getConnection(Socket socket) throws IOException {

				return new Connection(socket,true) {

					@Override
					public SSLContext getSSLContext(String sslOrTsl)throws IOException {
						return null;
					}

				};
			}
		});

		svr.setProcessorFactory(new IProcessorFactory() {

			
			public IProcessor getProcessor() {

				return new AbstractCommandProcessor() {
					private static final long serialVersionUID = 1L;

					public String translateResponseCode(int code) {
						return ""+code;
					}

					
					@Override
					public ICommandFactory getCommandFactory() {
						return new ICommandFactory() {							
							private static final long serialVersionUID = 1L;

							@Override
							public ICommand getCommand(IRequestContext context) {
								String cmd = context.getNextToken();								
								return commands.get(cmd);
							}
						};
					}
				};
			}
		});

		
		svr.start();
		try {
			int cnt = 0;
			// wait for the server to start
			while( cnt < 50 && !svr.isRunning()) {
				try {
					cnt++;
					Thread.sleep(100);
				} catch (InterruptedException e) {
				}
			}
			assertTrue(svr.isRunning());

			String msgs [] = {
					"text1",
					"test2"
			};

			/**
			 * Create s simple client that will send commands to the server and 
			 * validate the response.
			 */
			try(CommandClient client = new CommandClient("localhost",svr.getLocalPort())){
				assertTrue(client.connect(), "Can't connect to echo server"); 
			
				ICommandResponse resp = client.executeCommand(LOGING_COMMAND,"echoUser","password");
			
				if( !resp.isPositive()) {
					System.out.println("Bad login "+resp);
				}
			
				assertTrue(resp.isPositive(), "Can't login to echo server");
			
				for (int idx = 0; idx < msgs.length; idx++) {

					resp = client.executeCommand(ECHO_COMMAND,msgs[idx]);
					if( !resp.isPositive()) {
						System.out.println("Bad echo response='"+resp+"'");
					}
					// positive response
				
					assertTrue(resp.isPositive(), "Did not get a positive response");
					assertEquals(msgs[idx],resp.getResponseText());

				}
			}
		} finally {
			svr.stop();
		}

	}


}
