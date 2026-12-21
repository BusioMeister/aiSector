import com.mongodb.MongoSocketException;
import com.mongodb.client.MongoClients;
import org.bson.Document;

/** Used only by the panel after the Paper processes have completed their saves. */
class StopOfflineMongo {
    public static void main(String[] args) {
        try (var mongo = MongoClients.create("mongodb://127.0.0.1:27027/?serverSelectionTimeoutMS=3000&socketTimeoutMS=10000")) {
            try {
                mongo.getDatabase("admin").runCommand(new Document("shutdown", 1).append("timeoutSecs", 5));
            } catch (MongoSocketException expected) {
                // A successful shutdown can close the socket before returning. The panel checks the owned process.
            }
        }
    }
}
