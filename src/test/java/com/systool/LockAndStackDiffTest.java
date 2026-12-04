package com.systool;

import com.systool.model.LockAnalysisResult;
import com.systool.model.StackDiffResult;
import com.systool.model.ThreadDiffItem;
import com.systool.model.ThreadDumpSnapshot;
import com.systool.parser.JStackParser;
import com.systool.parser.LockAnalyzer;
import com.systool.parser.StackDiffAnalyzer;
import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;

/**
 * 锁竞争分析（死锁置顶/空闲条件等待区分）与多次堆栈对比测试。
 */
public class LockAndStackDiffTest {

    @Test
    public void testLockContentionAndConditionSeparation() {
        String dump = "\"holder\" #1 prio=5 tid=0x01 nid=0x01 runnable\n"
                + "   java.lang.Thread.State: RUNNABLE\n"
                + "\tat com.demo.Pay.doPay(Pay.java:20)\n"
                + "\t- locked <0x0000000711111111> (a java.lang.Object)\n\n"
                + "\"waiter-1\" #2 prio=5 tid=0x02 nid=0x02 waiting for monitor entry\n"
                + "   java.lang.Thread.State: BLOCKED (on object monitor)\n"
                + "\tat com.demo.Pay.doPay(Pay.java:18)\n"
                + "\t- waiting to lock <0x0000000711111111> (a java.lang.Object)\n\n"
                + "\"pool-idle-1\" #3 prio=5 tid=0x03 nid=0x03 waiting on condition\n"
                + "   java.lang.Thread.State: WAITING (parking)\n"
                + "\tat sun.misc.Unsafe.park(Native Method)\n"
                + "\t- parking to wait for  <0x0000000722222222> (a java.util.concurrent.locks.AbstractQueuedSynchronizer$ConditionObject)\n";

        ThreadDumpSnapshot snap = JStackParser.parse("s1", 1000L, 1, "jstack", false, dump);
        LockAnalysisResult res = LockAnalyzer.analyze(snap);

        Assert.assertEquals(1, res.getContentions().size());
        Assert.assertEquals("0x0000000711111111", res.getContentions().get(0).getLockAddress());
        Assert.assertEquals(1, res.getContentions().get(0).getWaitingCount());
        Assert.assertEquals("holder", res.getContentions().get(0).getOwnerThread().getName());
        Assert.assertEquals(1, res.getConditionWaits().size());
    }

    @Test
    public void testStackDiffDetectsStuckRunnableAndBlocked() {
        String f1 = "\"stuck-biz\" #10 tid=0x10 nid=0x10 runnable\n"
                + "   java.lang.Thread.State: RUNNABLE\n"
                + "\tat com.demo.Loop.spin(Loop.java:99)\n\n"
                + "\"blk\" #11 tid=0x11 nid=0x11 waiting for monitor entry\n"
                + "   java.lang.Thread.State: BLOCKED\n"
                + "\tat com.demo.Sync.enter(Sync.java:12)\n\n"
                + "\"idle-nio\" #12 tid=0x12 nid=0x12 runnable\n"
                + "   java.lang.Thread.State: RUNNABLE\n"
                + "\tat sun.nio.ch.EPoll.wait(Native Method)\n";

        String f2 = f1 + "\n\"new-worker\" #13 tid=0x13 nid=0x13 runnable\n"
                + "   java.lang.Thread.State: RUNNABLE\n"
                + "\tat com.demo.Task.run(Task.java:5)\n";

        ThreadDumpSnapshot s1 = JStackParser.parse("1", 1000L, 1, "jstack", false, f1);
        ThreadDumpSnapshot s2 = JStackParser.parse("2", 3000L, 1, "jstack", false, f2);

        StackDiffResult diff = StackDiffAnalyzer.analyze(Arrays.asList(s1, s2));
        Assert.assertEquals(1, diff.getStuckRunnableCount());
        Assert.assertEquals(1, diff.getStuckBlockedCount());
        Assert.assertEquals(1, diff.getNewThreadCount());
        Assert.assertEquals(ThreadDiffItem.ChangeCategory.STUCK_BLOCKED, diff.getItems().get(0).getCategory());
        Assert.assertEquals(ThreadDiffItem.ChangeCategory.STUCK_RUNNABLE, diff.getItems().get(1).getCategory());
        Assert.assertFalse(diff.getHotMethods().isEmpty());
    }
}
