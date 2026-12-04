// implements: [W6, AS13, AS23, T8] — mail achter een port: SMTP-adapter (EU-provider) en stub (lokaal/tests)
package nl.voorraad.mail

import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.mail.SimpleMailMessage
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.stereotype.Component
import java.util.concurrent.CopyOnWriteArrayList

data class Mail(val to: String, val subject: String, val body: String)

fun interface MailPort {
    fun send(mail: Mail)
}

@Component
@ConditionalOnProperty(name = ["voorraad.mail"], havingValue = "smtp", matchIfMissing = true)
class SmtpMail(private val sender: JavaMailSender, @Value("\${voorraad.mail-from:noreply@voorraad.local}") private val from: String) : MailPort {
    override fun send(mail: Mail) {
        sender.send(SimpleMailMessage().apply { setFrom(from); setTo(mail.to); subject = mail.subject; text = mail.body })
    }
}

@Component
@ConditionalOnProperty(name = ["voorraad.mail"], havingValue = "stub")
class StubMail : MailPort {
    val sent: MutableList<Mail> = CopyOnWriteArrayList()

    override fun send(mail: Mail) {
        sent += mail
    }
}
