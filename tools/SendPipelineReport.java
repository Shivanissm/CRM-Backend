import com.brideside.crm.entity.User;
import com.brideside.crm.service.EmailService;
import com.brideside.crm.service.PipelineDailyReportService;
import jakarta.mail.internet.MimeMessage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

public class SendPipelineReport {
    public static void main(String[] args) throws Exception {
        Properties env = new Properties();
        for (String line : Files.readAllLines(Path.of(".env"))) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || !trimmed.contains("=")) {
                continue;
            }
            int split = trimmed.indexOf('=');
            env.setProperty(trimmed.substring(0, split).trim(), trimmed.substring(split + 1).trim());
        }

        String host = env.getProperty("DB_HOST");
        String database = env.getProperty("DB_DATABASE");
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("com.mysql.cj.jdbc.Driver");
        dataSource.setUrl("jdbc:mysql://" + host + "/" + database
                + "?useSSL=true&allowPublicKeyRetrieval=true&serverTimezone=Asia/Kolkata");
        dataSource.setUsername(env.getProperty("DB_USER"));
        dataSource.setPassword(env.getProperty("DB_PASSWORD"));

        JavaMailSenderImpl mailSender = new JavaMailSenderImpl();
        mailSender.setHost(env.getProperty("MAIL_HOST", "smtp.gmail.com"));
        mailSender.setPort(Integer.parseInt(env.getProperty("MAIL_PORT", "587")));
        mailSender.setUsername(env.getProperty("MAIL_USERNAME"));
        mailSender.setPassword(env.getProperty("MAIL_PASSWORD"));
        Properties mailProps = mailSender.getJavaMailProperties();
        mailProps.put("mail.smtp.auth", "true");
        mailProps.put("mail.smtp.starttls.enable", "true");
        mailProps.put("mail.smtp.starttls.required", "true");

        String fromEmail = env.getProperty("MAIL_FROM");
        String fromName = env.getProperty("MAIL_FROM_NAME", "House of Barqat CRM");
        EmailService emailService = new EmailService() {
            @Override
            public void sendInvitationEmail(User user, String token) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void sendPasswordResetEmail(User user, String token) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void sendTestEmail(String toEmail, String subject, String message) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void sendHtmlEmail(String toEmail, String subject, String html, String plainTextFallback) {
                try {
                    MimeMessage message = mailSender.createMimeMessage();
                    MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
                    helper.setFrom(fromEmail, fromName);
                    helper.setTo(toEmail);
                    helper.setSubject(subject);
                    helper.setText(plainTextFallback == null ? "" : plainTextFallback, html == null ? "" : html);
                    mailSender.send(message);
                } catch (Exception ex) {
                    throw new IllegalStateException("Mail send failed for " + toEmail, ex);
                }
            }

            @Override
            public void sendHtmlEmailWithCc(String toEmail, List<String> ccEmails, String subject, String html, String plainTextFallback) {
                throw new UnsupportedOperationException();
            }
        };

        PipelineDailyReportService report = new PipelineDailyReportService(
                new JdbcTemplate(dataSource),
                emailService,
                new org.springframework.core.env.StandardEnvironment()
        );

        System.out.println("not_sent");
        for (String email : report.recipientEmails()) {
            System.out.println("daily_recipient=" + email);
        }
    }
}
