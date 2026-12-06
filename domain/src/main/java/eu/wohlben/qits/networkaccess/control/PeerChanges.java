package eu.wohlben.qits.networkaccess.control;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Status;
import jakarta.transaction.Synchronization;
import jakarta.transaction.TransactionSynchronizationRegistry;
import java.time.Duration;

/**
 * Wakes the waiting peer long-polls ({@code GET /private-edges/{application}/peers}, qits-3259) when
 * this process changed the ACTIVE peers. A counter that only grows: a poll reads it, reads the set,
 * and waits for the counter to move. The signal comes after the commit, so a woken poll reads the
 * new set. A change another replica made is not signalled here; the poll then sees it at its next
 * read, which {@link #await} bounds by its timeout.
 */
@ApplicationScoped
public class PeerChanges {

  @Inject TransactionSynchronizationRegistry transactions;

  private final Object lock = new Object();

  private long count;

  /** How many changes this process has signalled so far. */
  public long count() {
    synchronized (lock) {
      return count;
    }
  }

  /** Signals once the current transaction commits; at once when there is none. */
  public void afterCommit() {
    if (transactions == null || transactions.getTransactionKey() == null) {
      signal();
      return;
    }
    transactions.registerInterposedSynchronization(
        new Synchronization() {
          @Override
          public void beforeCompletion() {}

          @Override
          public void afterCompletion(int status) {
            if (status == Status.STATUS_COMMITTED) {
              signal();
            }
          }
        });
  }

  /** Wakes every waiter. */
  public void signal() {
    synchronized (lock) {
      count++;
      lock.notifyAll();
    }
  }

  /**
   * Waits until the count is past {@code seen} or {@code timeout} has passed.
   *
   * @return whether the count moved
   */
  public boolean await(long seen, Duration timeout) throws InterruptedException {
    long deadline = System.nanoTime() + timeout.toNanos();
    synchronized (lock) {
      while (count == seen) {
        long left = deadline - System.nanoTime();
        if (left <= 0) {
          return false;
        }
        lock.wait(Math.max(1, left / 1_000_000));
      }
      return true;
    }
  }
}
