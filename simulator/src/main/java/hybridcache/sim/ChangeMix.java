package hybridcache.sim;

/** Share of inserts, deletes, price changes and text changes, in percent (D9). */
public enum ChangeMix {
    BALANCED(25, 25, 40, 10),
    PRICE_HEAVY(10, 10, 75, 5),
    CHURN(45, 45, 5, 5);

    final int insert;
    final int delete;
    final int price;
    final int text;

    ChangeMix(int insert, int delete, int price, int text) {
        this.insert = insert;
        this.delete = delete;
        this.price = price;
        this.text = text;
    }
}
