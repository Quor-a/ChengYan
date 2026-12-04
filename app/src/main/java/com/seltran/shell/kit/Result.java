package com.seltran.shell.kit;

/** 统一的调用结果。所有控制方法都不抛异常，失败原因写进 message。 */
public final class Result {
    public final boolean ok;
    public final String message;

    private Result(boolean ok, String message) {
        this.ok = ok;
        this.message = message;
    }

    public static Result ok(String msg) {
        return new Result(true, msg);
    }

    public static Result fail(String msg) {
        return new Result(false, msg);
    }

    /** 把异常转成可读的失败结果，SecurityException 单独提示权限不足 */
    public static Result error(String action, Throwable t) {
        Throwable root = t;
        while (root.getCause() != null) root = root.getCause();
        String type = root.getClass().getSimpleName();
        String msg = root.getMessage() == null ? "" : ": " + root.getMessage();
        if (root instanceof SecurityException) {
            return fail(action + " → 权限不足（服务端拒绝）" + msg);
        }
        return fail(action + " → " + type + msg);
    }

    @Override
    public String toString() {
        return (ok ? "✔ " : "✘ ") + message;
    }
}
