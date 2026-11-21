import test from 'node:test';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

test('parallel downloads share the storage allowance and release failed reservations', () => {
  const dir = mkdtempSync(join(tmpdir(), 'car-download-budget-'));
  try {
    const harness = join(dir, 'BudgetHarness.java');
    writeFileSync(harness, `package app.morphe.extension.music.patches.jam;
      public class BudgetHarness {
        public static void main(String[] args) {
          CarDownloadBudget budget = new CarDownloadBudget(n -> n <= 100);
          var a = java.util.concurrent.CompletableFuture.supplyAsync(() -> budget.allow("a", 60));
          var b = java.util.concurrent.CompletableFuture.supplyAsync(() -> budget.allow("b", 60));
          if (a.join() == b.join()) throw new AssertionError("must accept exactly one reservation");
          String winner = a.join() ? "a" : "b";
          String loser = a.join() ? "b" : "a";
          if (!budget.allow(winner, 60) || !budget.denied(loser)) throw new AssertionError();
          budget.finish(winner, 60);
          if (budget.allow("c", 41) || !budget.allow("d", 40)) throw new AssertionError();
          budget.finish("d", -1);
          if (!budget.allow("e", 40)) throw new AssertionError();
        }
      }`);
    execFileSync('javac', ['-d', dir, 'android/overlay/CarDownloadBudget.java', harness]);
    execFileSync('java', ['-cp', dir, 'app.morphe.extension.music.patches.jam.BudgetHarness']);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
