package hybridcache.sim;

/** Result-shape settings shared by every strategy: K, L, R and the RRF constant. */
record SimParams(int topK, int depthL, int spareR, int rrfK) {
    static final SimParams DEFAULT = new SimParams(10, 100, 50, 60);

    int capacityD() {
        return depthL + spareR;
    }
}
