/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.invocation;

import java.util.ArrayList;
import java.util.List;

/**
 * What the calls that run inside each other on one thread share: the thread, the connections it was lent, the commit
 * that is under way and whether an audit record is being written. Its monitor guards all of it, and what the calls and
 * their watches say of themselves; nobody waits while holding it.
 */
final class CallThread {

    /** The packages of the database's driver. PostgreSQL is the database a host runs on. */
    private static final String DRIVER = "org.postgresql.";

    private final Thread thread = Thread.currentThread();
    /** The connections the calls hold, the one lent last at the end. */
    private final List<Lent> lent = new ArrayList<>();
    /** The connection a commit is under way on, or {@code null}. */
    private Lent committing;
    private int audits;
    /** The call the thread is in now, inside all the others. */
    private RunningCall innermost;

    /** The thread is in {@code call} now, or back in it. */
    synchronized void isIn(RunningCall call) {
        innermost = call;
    }

    /**
     * Lends a connection to {@code call}.
     *
     * @param own whether the transaction it is for is the call's own
     */
    synchronized Loan lend(RunningCall call, boolean own, LentConnection connection) {
        Lent loan = new Lent(call, own, connection);
        lent.add(loan);
        return loan;
    }

    /**
     * Takes back the connections that {@code call}, and those inside it, were lent.
     *
     * @return those that could be taken, the one lent last first: a statement can only be running on that one
     */
    synchronized List<LentConnection> takeBack(RunningCall call) {
        List<LentConnection> taken = new ArrayList<>();
        for (int last = lent.size() - 1; last >= 0; last--) {
            Lent loan = lent.get(last);
            if (loan.call.isIn(call) && loan.connection.takeBack()) {
                lent.remove(last);
                taken.add(loan.connection);
            }
        }
        return taken;
    }

    /** The connection a commit is under way on, or {@code null}. */
    synchronized LentConnection committing() {
        return committing == null ? null : committing.connection;
    }

    /**
     * Takes the connection back that a commit is under way on: nobody knows what became of the commit, and nothing on
     * the thread needs to be left alone for it any more.
     */
    synchronized boolean cutOff() {
        Lent cut = committing;
        if (!cut.connection.takeBack()) {
            return false;
        }
        committing = null;
        lent.remove(cut);
        cut.call.commitCutOff();
        databaseSilent();
        return true;
    }

    /** The database did not answer: the calls whose time is up ran out of it for that. */
    synchronized void databaseSilent() {
        for (RunningCall call = innermost; call != null; call = call.outer()) {
            if (call.isOver()) {
                call.databaseSilent();
            }
        }
    }

    /** Whether the thread is in a watched call inside {@code outer} whose time is up as well: that one is what it is at. */
    synchronized boolean isLateInside(RunningCall outer) {
        for (RunningCall call = innermost; call != null && call != outer; call = call.outer()) {
            if (call.watch() != null && call.isOver()) {
                return true;
            }
        }
        return false;
    }

    /** Whether the thread must be left alone now: a commit is under way, or an audit record is being written. */
    synchronized boolean leftAlone() {
        return committing != null || audits > 0;
    }

    /** An audit record is written from now on, as a call of its own; what the calls here are due has to wait. */
    synchronized void auditBegins() {
        audits++;
    }

    /**
     * The record is written, or was not: {@code told}, the call it tells about, and those around it go on.
     *
     * @param databaseSilent whether the database kept the record, and so these calls too
     */
    synchronized void auditEnds(RunningCall told, boolean databaseSilent) {
        audits--;
        if (databaseSilent) {
            databaseSilent();
        }
        for (RunningCall call = told; call != null; call = call.outer()) {
            if (call.watch() != null) {
                call.watch().goOn(false);
            }
        }
    }

    void interrupt() {
        thread.interrupt();
    }

    StackTraceElement[] stack() {
        return thread.getStackTrace();
    }

    /** Whether the thread is in the database's driver, waiting for an answer: only the database ends that. */
    boolean inDriver() {
        for (StackTraceElement frame : thread.getStackTrace()) {
            if (frame.getClassName().startsWith(DRIVER)) {
                return true;
            }
        }
        return false;
    }

    /** One connection, the call it was lent to and whether that call's own transaction runs on it. */
    private final class Lent implements Loan {

        private final RunningCall call;
        private final boolean own;
        private final LentConnection connection;

        Lent(RunningCall call, boolean own, LentConnection connection) {
            this.call = call;
            this.own = own;
            this.connection = connection;
        }

        @Override
        public boolean commits() {
            synchronized (CallThread.this) {
                if (!call.commits(own)) {
                    return false;
                }
                committing = this;
                return true;
            }
        }

        @Override
        public void committed(boolean succeeded) {
            synchronized (CallThread.this) {
                committing = null;
                call.committed(succeeded);
            }
        }

        @Override
        public void returned() {
            synchronized (CallThread.this) {
                lent.remove(this);
            }
        }
    }
}
