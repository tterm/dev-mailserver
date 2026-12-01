/*
 * Copyright 2025 Thomas Termin (thomas-termin.com)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * ---------------------------------------------------------------------------
 * This file is based on work from the original "test-mail-server" project
 * by Eugene Khrustalev, licensed under the Apache License 2.0.
 *
 * Modifications made by Thomas Termin (2025):
 *  - Renamed Java package structure to com.thomastermin.devmailserver
 *  - Minor refactoring to support the new namespace
 * ---------------------------------------------------------------------------
 */

package com.thomas_termin.devmailserver;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInboundHandler;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.DelimiterBasedFrameDecoder;
import io.netty.handler.codec.Delimiters;
import io.netty.handler.codec.string.StringDecoder;
import io.netty.handler.codec.string.StringEncoder;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.CharsetUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.thomas_termin.devmailserver.ui.Application;

/**
 * Mail server.
 *
 * @author <a href="mailto:eugene.khrustalev@gmail.com">Eugene Khrustalev</a>
 */
public class MailServer {

    private static final Logger LOGGER = LoggerFactory.getLogger(MailServer.class);
    static MailServer INSTANCE; // package visible for testing purpose
    //
    private final NioEventLoopGroup bossGroup = new DaemonEventLoopGroup("listener-");
    private final NioEventLoopGroup workerGroup = new DaemonEventLoopGroup("worker-");
    private final Mailboxes mailboxes;
    //
    private int smtpPort = 2500;
    private Channel smtpChannel;
    private int pop3Port = 1100;
    private Channel pop3Channel;
    /**
     * {@code true} if all incoming SMTP messages must be redirected to the senders mailbox.
     */
    private boolean redirectToSender;

    /**
     * Creates a server channel manager.
     *
     * @param mailboxes user mailboxes manager
     */
    public MailServer(Mailboxes mailboxes) {
        this.mailboxes = mailboxes;
    }

    public static MailServer getInstance() {
        return INSTANCE;
    }

    /**
     * Application entry-point.
     *
     * @param args command line arguments
     * @throws Exception if any
     */
    public static void main(String[] args) throws Exception {
        File mailboxesDir = new File(
            System.getProperty("user.dir", System.getProperty("user.home")), ".test-mail-server");

        // Parse command line arguments
        final Map<String, String> cmdLine;
        try {
            cmdLine = parseArgs(args);
        } catch (IllegalArgumentException ex) {
            System.err.println(ex.getMessage());
            printHelp(mailboxesDir);
            return;
        }

        if (cmdLine.containsKey("h")) {
            printHelp(mailboxesDir);
            return;
        }

        mailboxesDir = new File(cmdLine.getOrDefault("m", mailboxesDir.getPath()));
        if (!mailboxesDir.exists()) {
            if (!mailboxesDir.mkdirs()) {
                LOGGER.error("Could not create directory '{}'", mailboxesDir.getAbsolutePath());
                return;
            }
        }
        INSTANCE = new MailServer(new Mailboxes(mailboxesDir));
        INSTANCE.redirectToSender = cmdLine.containsKey("sr");

        int port = Integer.parseInt(cmdLine.getOrDefault("s", "0"));
        if (port > 0) {
            INSTANCE.startSMTP(port);
        }

        port = Integer.parseInt(cmdLine.getOrDefault("p", "0"));
        if (port > 0) {
            INSTANCE.startPOP3(port);
        }

        if (INSTANCE.smtpChannel == null && INSTANCE.pop3Channel == null && cmdLine.containsKey("c")) {
            printHelp(mailboxesDir);
            return;
        }

        if (!cmdLine.containsKey("c")) {
            // Start the GUI
            Application.launch(Application.class, args);
        } else {
            // Add shutdown hook
            Runtime.getRuntime().addShutdownHook(new Thread(INSTANCE::shutdown));
            // Wait for channels
            if (INSTANCE.smtpChannel != null) {
                INSTANCE.smtpChannel.closeFuture().sync();
            }
            if (INSTANCE.pop3Channel != null) {
                INSTANCE.pop3Channel.closeFuture().sync();
            }
        }
    }

    /** Supported options: short name, long name, takes a value, description. */
    private static final String[][] OPTIONS = {
        {"h", "help", "false", "This help"},
        {"s", "smtp-port", "true", "SMTP port to listen to"},
        {"sr", "smtp-redirect", "false", "Redirect all incoming messages to sender"},
        {"p", "pop3-port", "true", "POP3 port to listen to"},
        {"c", "console", "false", "Start application in console mode with no GUI"},
        {"m", "mail-dir", "true", "Directory to store mailboxes"},
    };

    /**
     * Parses command line arguments.
     *
     * @param args command line arguments
     * @return map of short option name to its value (empty string for flags)
     * @throws IllegalArgumentException if an option is unknown or misses its value
     */
    static Map<String, String> parseArgs(String[] args) {
        final Map<String, String> result = new HashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            String value = null;
            final boolean isLong = arg.startsWith("--");
            if (!isLong && !arg.startsWith("-")) {
                continue; // not an option (ignored, may be consumed by the GUI)
            }
            String name = arg.substring(isLong ? 2 : 1);
            final int eq = name.indexOf('=');
            if (eq >= 0) {
                value = name.substring(eq + 1);
                name = name.substring(0, eq);
            }
            String[] option = null;
            for (String[] candidate : OPTIONS) {
                if (name.equals(candidate[isLong ? 1 : 0])) {
                    option = candidate;
                    break;
                }
            }
            if (option == null) {
                throw new IllegalArgumentException("Unrecognized option: " + arg);
            }
            if (Boolean.parseBoolean(option[2])) {
                if (value == null) {
                    if (i + 1 >= args.length) {
                        throw new IllegalArgumentException("Missing argument for option: " + arg);
                    }
                    value = args[++i];
                }
            } else {
                value = "";
            }
            result.put(option[0], value);
        }
        return result;
    }

    private static void printHelp(File defaultMailDir) {
        final StringBuilder sb = new StringBuilder("usage: test-mail-server\n");
        for (String[] o : OPTIONS) {
            final String arg = Boolean.parseBoolean(o[2]) ? " <arg>" : "";
            String line = String.format(" -%s,--%s%s", o[0], o[1], arg);
            sb.append(String.format("%-28s %s", line, o[3]));
            if (o[0].equals("m")) {
                sb.append(". Default is ").append(defaultMailDir.getPath());
            }
            sb.append('\n');
        }
        System.out.print(sb);
    }

    /**
     * Tests if SMTP server started.
     *
     * @return {@code true} if SMTP started and alive
     */
    public boolean isSMTPStarted() {
        return smtpChannel != null && smtpChannel.isActive();
    }

    /**
     * Starts the SMTP server on the given port.
     *
     * @param port port to listen to
     * @throws Exception if any
     */
    public Channel startSMTP(int port) {
        stopSMTP();
        LOGGER.info("Starting SMTP server on port {}...", port);
        smtpPort = port;
        return smtpChannel = startChannel(port, new SMTPHandler());
    }

    /**
     * Stops the SMTP server.
     */
    public void stopSMTP() {
        if (isSMTPStarted()) {
            LOGGER.info("Stopping SMTP server...");
            stopChannel(smtpChannel);
            smtpChannel = null;
        }
    }

    public int getSmtpPort() {
        return smtpPort;
    }

    /**
     * Tests if POP3 server started.
     *
     * @return {@code true} if POP3 started and alive
     */
    public boolean isPOP3Started() {
        return pop3Channel != null && pop3Channel.isActive();
    }

    /**
     * Starts the POP3 server on the given port.
     *
     * @param port port to listen to
     * @throws Exception if any
     */
    public Channel startPOP3(int port) {
        stopPOP3();
        LOGGER.info("Starting POP3 server on port {}...", port);
        pop3Port = port;
        return pop3Channel = startChannel(port, new POP3Handler());
    }

    /**
     * Stops the POP3 server.
     */
    public void stopPOP3() {
        if (isPOP3Started()) {
            LOGGER.info("Stopping POP3 server...");
            stopChannel(pop3Channel);
            pop3Channel = null;
        }
    }

    public int getPop3Port() {
        return pop3Port;
    }

    private void stopChannel(Channel channel) {
        if (channel != null && channel.isActive()) {
            channel.close();
        }
    }

    public boolean isRedirectToSender() {
        return redirectToSender;
    }

    public void setRedirectToSender(boolean redirectToSender) {
        this.redirectToSender = redirectToSender;
    }

    public Mailboxes getMailboxes() {
        return mailboxes;
    }

    /**
     * Shuts down all servers and close all listening sockets.
     */
    public void shutdown() {
        stopChannel(smtpChannel);
        stopChannel(pop3Channel);

        bossGroup.shutdownGracefully();
        workerGroup.shutdownGracefully();
    }

    /**
     * Adds and starts a new server.
     *
     * @param port    TCP port to listen to
     * @param handler server handler
     * @return server channel
     */
    private Channel startChannel(int port, ChannelInboundHandler handler) {
        final Channel channel = new ServerBootstrap()
            .group(bossGroup, workerGroup)
            .channel(NioServerSocketChannel.class)
            .childHandler(new ChannelInitializer<SocketChannel>() {
                @Override
                protected void initChannel(SocketChannel channel) {
                    // Keep alive timeout
                    channel.pipeline().addLast("keepAliveHandler",
                        new IdleStateHandler(60, 30, 0));
                    // Line delimeter based decoder
                    channel.pipeline().addLast("frameDecoder",
                        new DelimiterBasedFrameDecoder(16384, Delimiters.lineDelimiter()));
                    // String decoder
                    channel.pipeline().addLast("stringDecoder",
                        new StringDecoder(CharsetUtil.US_ASCII));
                    // Line delimeter based decoder
                    channel.pipeline().addLast("stringEncoder", new StringEncoder(CharsetUtil.US_ASCII));
                    // Protocol handler
                    channel.pipeline().addLast(handler);
                }
            })
            .option(ChannelOption.SO_BACKLOG, 128)
            .childOption(ChannelOption.SO_KEEPALIVE, true)
            .bind(port)
            .channel();
        syncChannel(channel);
        return channel;
    }

    /**
     * Starts a background thread that syncs the given channel.
     *
     * @param channel channel to sync
     */
    private void syncChannel(Channel channel) {
        final Runnable task = () -> {
            try {
                channel.closeFuture().sync();
            } catch (InterruptedException ex) {
                /* do nothing */
            }
        };
        final Thread thread = new Thread(task);
        thread.setName("sync-channel-" + channel.id());
        thread.setDaemon(true);
        thread.start();
    }
}
