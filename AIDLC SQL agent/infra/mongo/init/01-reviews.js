// Learning walkthrough: Initializes the document collection, schema validator, index and least-privilege reader used by the local review connector.
const feedback = db.getSiblingDB("feedback");

feedback.createCollection("olist_reviews", {
    validator: {
        $jsonSchema: {
            bsonType: "object",
            required: ["_id", "order_id", "review_id", "rating"],
            properties: {
                _id: { bsonType: ["int", "long"], minimum: 1 },
                order_id: { bsonType: "string", pattern: "^[0-9a-f]{32}$" },
                review_id: { bsonType: "string", pattern: "^[0-9a-f]{32}$" },
                rating: { bsonType: ["int", "long"], minimum: 1, maximum: 5 }
            }
        }
    }
});

feedback.olist_reviews.createIndex({ order_id: 1, _id: 1 }, { collation: { locale: "simple" } });

feedback.createRole({
    role: "fqe_reviews_reader",
    privileges: [{ resource: { db: "feedback", collection: "olist_reviews" }, actions: ["find"] }],
    roles: []
});

feedback.createUser({
    user: "fqe_reader",
    pwd: process.env.FQE_MONGO_READER_PASSWORD,
    roles: [{ role: "fqe_reviews_reader", db: "feedback" }]
});
