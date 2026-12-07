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

import java.io.IOException;
import java.net.Socket;
import java.nio.ByteBuffer;

import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.iam.ParleyPermission;
import us.bringardner.parley.iam.ProtectedResource;
import us.bringardner.parley.net.client.CommandClient;
import us.bringardner.parley.net.client.ICommandResponse;
import us.bringardner.parley.net.server.AbstractCommandProcessor;
import us.bringardner.parley.net.server.ICommand;
import us.bringardner.parley.net.server.ICommandFactory;
import us.bringardner.parley.net.server.ICommandProcessor;
import us.bringardner.parley.net.server.IRequestContext;
import us.bringardner.parley.net.nio.INioConnection;
import us.bringardner.parley.net.nio.INioHandler;
import us.bringardner.parley.net.nio.LineFrameDecoder;
import us.bringardner.parley.net.nio.NioServer;
import us.bringardner.parley.net.server.BlockingServer;

public class TestNetFramework {

	public static final String ECHO_COMMAND = "Echo";

	@Test
	public void testEchoServer() throws IOException {

		// 0 = any free port, so tests don't collide with each other or other programs
		int port = 0;

		/**
		 * Create a simple server that will echo all commands back to the client.
		 */
		BlockingServer svr = new BlockingServer(port,"EchoServer");
			
		svr.setConnectionFactory(new IConnectionFactory() {

			public IConnection getConnection(Socket socket) throws IOException {

				return new SocketConnection(socket, true);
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
					public AuthorizationResult checkPermission(ParleyPermission needed, ProtectedResource resource) {
						return AuthorizationResult.allowed("everyone");
					}
					@Override
					public ICommandFactory getCommandFactory() {
						return new ICommandFactory() {

							private static final long serialVersionUID = 1L;

							public ICommand getCommand(IRequestContext context) {
								ICommand ret = null;

								String cmd = context.getNextToken();
								if( ECHO_COMMAND.equals(cmd)) {
									return new ICommand() {

										private static final long serialVersionUID = 1L;

										public ParleyPermission getPermission() {
											return null;
										}

										public String getName() {
											return ECHO_COMMAND;
										}

										public void execute(ICommandProcessor processor, IRequestContext context)
												throws IOException {
											//  Get the values and return them
											String text = context.getRemainingTokens();
											processor.reply(REPLY_200_GENERIC_OK, text);										
										}
									};
								}
								return ret;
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
				for (int idx = 0; idx < msgs.length; idx++) {

					ICommandResponse resp = client.executeCommand(ECHO_COMMAND,msgs[idx]);
					if( !resp.isPositive()) {
						System.out.println(resp);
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

	/**
	 * The same echo server as {@link #testEchoServer()}, built on the NIO server. The handler
	 * reads one line per frame and answers "Echo text" with "200 text", so the same blocking
	 * CommandClient talks to both servers.
	 */
	@Test
	public void testNioEchoServer() throws Exception {

		// 0 = any free port, so tests don't collide with each other or other programs
		int port = 0;

		NioServer svr = new NioServer(port,"NioEchoServer");
		svr.setDecoderFactory(LineFrameDecoder::new);
		svr.setHandlerFactory(() -> new INioHandler() {

			@Override
			public void onMessage(INioConnection connection, ByteBuffer frame) throws Exception {
				String line = LineFrameDecoder.toString(frame);
				String text = null;
				if( line.equals(ECHO_COMMAND) ) {
					text = "";
				} else if( line.startsWith(ECHO_COMMAND+" ") ) {
					text = line.substring(ECHO_COMMAND.length()+1);
				}

				if( text != null ) {
					connection.writeLine(IGenericResponseCode.REPLY_200_GENERIC_OK+" "+text);
				} else {
					connection.writeLine(IGenericResponseCode.REPLY_500_GENERIC_ERROR+" Not a valid command ("+line+").");
				}
			}
		});

		svr.startAndWait(5000);
		try {
			assertTrue(svr.isRunning());

			String msgs [] = {
					"text1",
					"test2"
			};

			try(CommandClient client = new CommandClient("localhost",svr.getLocalPort())){
				assertTrue(client.connect(), "Can't connect to nio echo server");
				for (int idx = 0; idx < msgs.length; idx++) {

					ICommandResponse resp = client.executeCommand(ECHO_COMMAND,msgs[idx]);
					assertTrue(resp.isPositive(), "Did not get a positive response: "+resp);
					assertEquals(msgs[idx],resp.getResponseText());
				}

				// A command the server doesn't know is refused
				ICommandResponse resp = client.executeCommand("NoSuchCommand","text");
				assertTrue(resp.isError(), "Unknown command should be an error: "+resp);
			}
		} finally {
			svr.stop(5000, false);
		}
	}


}
