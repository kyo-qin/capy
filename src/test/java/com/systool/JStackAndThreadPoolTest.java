package com.systool;

import com.systool.model.ThreadDumpSnapshot;
import com.systool.model.ThreadInfo;
import com.systool.model.ThreadPoolSummary;
import com.systool.parser.JStackParser;
import org.junit.Assert;
import org.junit.Test;

import java.util.List;

/**
 * JStack 解析（JDK 8/17/死锁/自有同步器/多段拆分）与线程池健康画像测试。
 */
public class JStackAndThreadPoolTest {

    @Test
    public void testParseJdk17AndOwnableSynchronizersAndPools() {
        String sample = "2026-12-03 18:00:00\n"
                + "Full thread dump OpenJDK 64-Bit Server VM (17.0.10+7 mixed mode):\n\n"
                + "\"http-nio-8080-exec-1\" #25 daemon prio=5 os_prio=0 cpu=1234.56ms elapsed=120.4s tid=0x00007f01 nid=0x1a2b runnable [0x00007000]\n"
                + "   java.lang.Thread.State: RUNNABLE\n"
                + "\tat com.example.OrderService.createOrder(OrderService.java:48)\n"
                + "\t- locked <0x0000000700001111> (a java.lang.Object)\n\n"
                + "\"http-nio-8080-exec-2\" #26 daemon prio=5 os_prio=0 cpu=50.00ms elapsed=120.4s tid=0x00007f02 nid=0x1a2c waiting for monitor entry [0x00007001]\n"
                + "   java.lang.Thread.State: BLOCKED (on object monitor)\n"
                + "\tat com.example.OrderService.createOrder(OrderService.java:42)\n"
                + "\t- waiting to lock <0x0000000700001111> (a java.lang.Object)\n\n"
                + "\"worker-1\" #30 prio=5 os_prio=0 tid=0x00007f03 nid=0x1a2d waiting on condition [0x00007002]\n"
                + "   java.lang.Thread.State: WAITING (parking)\n"
                + "\tat sun.misc.Unsafe.park(Native Method)\n"
                + "\t- parking to wait for  <0x0000000700002222> (a java.util.concurrent.locks.ReentrantLock$NonfairSync)\n"
                + "\n"
                + "   Locked ownable synchronizers:\n"
                + "\t- <0x0000000700003333> (a java.util.concurrent.locks.ReentrantLock$NonfairSync)\n";

        ThreadDumpSnapshot snap = JStackParser.parse("s1", 1000L, 100, "jstack -l", false, sample);
        Assert.assertEquals(3, snap.getTotalThreads());
        Assert.assertEquals(1, snap.getRunnableCount());
        Assert.assertEquals(1, snap.getBlockedCount());
        Assert.assertEquals(1, snap.getWaitingCount());

        ThreadInfo t1 = snap.getThreads().get(0);
        Assert.assertEquals("http-nio-8080-exec-1", t1.getName());
        Assert.assertEquals(1234.56, t1.getCpuMs(), 0.01);
        Assert.assertEquals("0x1a2b", t1.getNidHex());
        Assert.assertEquals(0x1a2bL, t1.getNidDec());

        ThreadInfo t3 = snap.getThreads().get(2);
        Assert.assertEquals(2, t3.getLockReferences().size());
        Assert.assertTrue(t3.getLockReferences().get(1).isHolding());

        List<ThreadPoolSummary> pools = snap.getThreadPools();
        Assert.assertEquals(2, pools.size());
        Assert.assertEquals("http-nio-*-exec-*", pools.get(0).getPoolPattern());
        Assert.assertEquals(2, pools.get(0).getTotalCount());
        Assert.assertEquals(100.0, pools.get(0).getBusyPercent(), 0.1);
    }

    @Test
    public void testParseMultiSnapshotsAndDeadlock() {
        String multi = "2026-12-03 18:00:00\n"
                + "Full thread dump Java HotSpot(TM) 64-Bit Server VM (25.492-b09 mixed mode):\n\n"
                + "\"A\" #10 prio=5 os_prio=0 tid=0x01 nid=0x11 runnable\n"
                + "   java.lang.Thread.State: RUNNABLE\n"
                + "\tat com.foo.Bar.run(Bar.java:10)\n\n"
                + "Found one Java-level deadlock:\n"
                + "=============================\n"
                + "\"A\":\n"
                + "  waiting to lock monitor 0x01 (object 0x00000007aaaa0001, a java.lang.Object),\n"
                + "  which is held by \"B\"\n"
                + "\"B\":\n"
                + "  waiting to lock monitor 0x02 (object 0x00000007aaaa0002, a java.lang.Object),\n"
                + "  which is held by \"A\"\n"
                + "Found 1 deadlock.\n\n"
                + "2026-12-03 18:00:02\n"
                + "Full thread dump Java HotSpot(TM) 64-Bit Server VM (25.492-b09 mixed mode):\n\n"
                + "\"A\" #10 prio=5 os_prio=0 tid=0x01 nid=0x11 runnable\n"
                + "   java.lang.Thread.State: RUNNABLE\n"
                + "\tat com.foo.Bar.run(Bar.java:10)\n";

        List<ThreadDumpSnapshot> list = JStackParser.parseMultiSnapshots(999, "offline.log", 2000L, multi);
        Assert.assertEquals(2, list.size());
        Assert.assertEquals(1, list.get(0).getDeadlocks().size());
        Assert.assertEquals(2, list.get(0).getDeadlocks().get(0).getThreadNames().size());
        Assert.assertTrue(list.get(0).isOfflineLoaded());
    }
}
