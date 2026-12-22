package app.newzuku.compat;

interface IProbe {
    void destroy() = 16777114;
    int uid() = 1;
    int pid() = 2;
    boolean hasContext() = 3;
    String run(String cmd) = 4;
    int spam(int bytes) = 5;
    String packageName() = 6;
}
