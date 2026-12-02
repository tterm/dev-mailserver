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

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import jakarta.mail.Authenticator;
import jakarta.mail.BodyPart;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.Multipart;
import jakarta.mail.PasswordAuthentication;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests.
 *
 * @author <a href="mailto:eugene@efo.ru">Eugene Khrustalev</a>
 */
public class MailServerTest {

    private static final String LOREM_IPSUM = """
            Lorem ipsum dolor sit amet, consectetur adipiscing elit,
            sed do eiusmod tempor incididunt ut labore et dolore magna aliqua.
            Ut enim ad minim veniam, quis nostrud exercitation ullamco laboris
            nisi ut aliquip ex ea commodo consequat. Duis aute irure dolor in
            reprehenderit in voluptate velit esse cillum dolore eu fugiat nulla
            pariatur. Excepteur sint occaecat cupidatat non proident, sunt in
            culpa qui officia deserunt mollit anim id est laborum.""";

    private static final String LOREM_IPSUM_RU_UTF8 = """
            Что такое Lorem Ipsum?
            Lorem Ipsum - это текст-"рыба", часто используемый в печати и вэб-дизайне.
            Lorem Ipsum является стандартной "рыбой" для текстов на латинице с начала XVI века.
            В то время некий безымянный печатник создал большую коллекцию размеров и форм шрифтов,
            используя Lorem Ipsum для распечатки образцов. Lorem Ipsum не только успешно пережил
            без заметных изменений пять веков, но и перешагнул в электронный дизайн.
            Его популяризации в новое время послужили публикация листов Letraset с образцами
            Lorem Ipsum в 60-х годах и, в более недавнее время, программы электронной вёрстки
            типа Aldus PageMaker, в шаблонах которых используется Lorem Ipsum.""";

    private static Properties props;

    @BeforeClass
    public static void setUp() throws Exception {
        Mailboxes mailboxes = new Mailboxes(new File(System.getProperty("java.io.tmpdir")));
        MailServer.INSTANCE = new MailServer(mailboxes);
        MailServer.INSTANCE.setRedirectToSender(true);
        MailServer.getInstance().startSMTP(2500);
        MailServer.getInstance().startPOP3(1100);

        props = new Properties();
        props.setProperty("mail.debug", "true");
        props.setProperty("mail.send.protocol", "smtp");
        props.setProperty("mail.smtp.host", "127.0.0.1");
        props.setProperty("mail.smtp.port", "2500");
        props.setProperty("mail.smtp.auth", "false");
        props.setProperty("mail.store.protocol", "pop3");
        props.setProperty("mail.pop3.host", "127.0.0.1");
        props.setProperty("mail.pop3.port", "1100");
        props.setProperty("mail.pop3.auth", "true");
    }

    @AfterClass
    public static void tearDown() {
        MailServer.getInstance().stopSMTP();
        MailServer.getInstance().stopPOP3();
    }

    @Test
    public void javamailTest() throws Exception {
        // Sending mail
        final Session session = Session.getInstance(props, new Authenticator() {
            @Override
            protected PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication("john.doe@example.com", "Pa$$word");
            }
        });
        final MimeMessage message = new MimeMessage(session);
        message.setSubject("Test message");
        message.setFrom(new InternetAddress("john.doe@example.com"));
        message.addRecipient(Message.RecipientType.TO, new InternetAddress("jane.doe@example.com", "Jane Doe"));
        message.addRecipient(Message.RecipientType.CC, new InternetAddress("john.doe@example.com"));
        message.addRecipient(Message.RecipientType.BCC, new InternetAddress("jeff.doe@example.com"));

        final Multipart multipart = new MimeMultipart();
        BodyPart bodyPart = new MimeBodyPart();
        bodyPart.setContent("Test message", "text/plain");
        multipart.addBodyPart(bodyPart);

        bodyPart = new MimeBodyPart();
        bodyPart.setContent(LOREM_IPSUM, "text/plain");
        bodyPart.setDisposition("attachment");
        bodyPart.setFileName("lorem-ipsum.txt");
        multipart.addBodyPart(bodyPart);

        bodyPart = new MimeBodyPart();
        bodyPart.setContent(LOREM_IPSUM_RU_UTF8, "text/plain; charset=utf-8");
        bodyPart.setDisposition("attachment");
        bodyPart.setFileName("lorem-ipsum.ru.txt");
        multipart.addBodyPart(bodyPart);

        message.setContent(multipart);

        Transport.send(message);

        // Receiving mail
        final Store store = session.getStore();
        store.connect();
        final Folder inbox = store.getFolder("INBOX");
        inbox.open(Folder.READ_WRITE);
        final Message[] messages = inbox.getMessages();
        assertNotNull(messages);
        assertTrue(messages.length >= 1);

        Message testMessage = null;
        for (Message mail : messages) {
            if (mail.isSet(Flags.Flag.DELETED)) {
                continue;
            }
            mail.setFlag(Flags.Flag.DELETED, true);
            if (testMessage == null && "Test message".equals(mail.getSubject())) {
                testMessage = mail;
            }
        }
        assertNotNull(testMessage);
        final Object content = testMessage.getContent();
        assertTrue(content instanceof Multipart);
        bodyPart = ((Multipart) content).getBodyPart(0);
        assertTrue(bodyPart.getContentType().startsWith("text/plain"));
        assertEquals("Test message", bodyPart.getContent());
        inbox.close(true);
    }

    @Test
    public void smtpCommandsAreCaseInsensitiveTest() throws Exception {
        try (Socket socket = new Socket("127.0.0.1", 2500)) {
            socket.setSoTimeout(5000);
            final BufferedReader in = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            final OutputStream out = socket.getOutputStream();
            assertReply("220", in);

            assertReply("250", in, out, "helo localhost");
            assertReply("250", in, out, "ehlo localhost");
            assertReply("250", in, out, "mail from:<case@example.com>");
            assertReply("250", in, out, "Rcpt To:<case@example.com>");
            assertReply("354", in, out, "data");
            assertReply("250", in, out, "Subject: case\r\n\r\nbody\r\n.");
            assertReply("250", in, out, "nOoP");
            assertReply("221", in, out, "quit");
        }
    }

    private static void assertReply(String code, BufferedReader in, OutputStream out, String command)
        throws IOException {
        out.write((command + "\r\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        assertReply(code, in);
    }

    private static void assertReply(String code, BufferedReader in) throws IOException {
        final String reply = in.readLine();
        assertNotNull(reply);
        assertTrue(reply, reply.startsWith(code));
    }
}