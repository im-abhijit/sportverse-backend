package co.sportverse.sportverse_backend;
import com.twilio.type.PhoneNumber;
import java.util.HashMap;
import com.twilio.Twilio;
import com.twilio.rest.api.v2010.account.Message;
import org.json.JSONObject;

public class Example {
    public static final String ACCOUNT_SID = System.getenv("TWILIO_ACCOUNT_SID");
    public static final String AUTH_TOKEN = System.getenv("TWILIO_AUTH_TOKEN");


    public static void main(String[] args) {
        Twilio.init(ACCOUNT_SID, AUTH_TOKEN);

        Message message =
                Message.creator(
                                new PhoneNumber("whatsapp:+91"),
                                new PhoneNumber("whatsapp:+14155238886"),
                                (String) null
                        )
                        .setContentSid("HXb5b62575e6e4ff6129ad7c8efe1f983e")
                        .setContentVariables(new JSONObject(new HashMap<String, Object>() {{
                            put("1", "22 July 2026");
                            put("2", "3:15pm");
                        }}).toString())
                        .create();

        System.out.println(message.getSid());
    }
}