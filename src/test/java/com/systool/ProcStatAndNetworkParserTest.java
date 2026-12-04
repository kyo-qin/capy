package com.systool;

import com.systool.model.NetworkAnalysisResult;
import com.systool.model.NetworkConnectionItem;
import com.systool.parser.NetworkParser;
import com.systool.parser.ProcStatParser;
import org.junit.Assert;
import org.junit.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * /proc 解析（含带空格和括号线程名）与四维网络聚合（含 view 只读端口过滤）测试。
 */
public class ProcStatAndNetworkParserTest {

    @Test
    public void testProcTaskStatWithSpacesAndParensInComm() {
        String statLine = "12345 (http-nio (worker) 1) R 1 100 100 0 -1 4194304 100 0 0 0 250 50 0 0 20 0 10 0 123456";
        ProcStatParser.TaskStatSample sample = ProcStatParser.parseProcTaskStat(statLine);
        Assert.assertNotNull(sample);
        Assert.assertEquals(12345L, sample.getTid());
        Assert.assertEquals("http-nio (worker) 1", sample.getComm());
        Assert.assertEquals('R', sample.getState());
        Assert.assertEquals(250L, sample.getUtimeTicks());
        Assert.assertEquals(50L, sample.getStimeTicks());
        Assert.assertEquals(300L, sample.getTotalTicks());

        // 100Hz 下 1 秒窗口增长 1 tick = 1.0% CPU；250Hz 下 1 秒增长 500 ticks = 200.0% CPU（2核打满）
        Assert.assertEquals(1.0, ProcStatParser.computeInstantCpuPercent(1L, 1_000_000_000L, 100L), 0.01);
        Assert.assertEquals(200.0, ProcStatParser.computeInstantCpuPercent(500L, 1_000_000_000L, 250L), 0.01);
        Assert.assertEquals(0.0, ProcStatParser.computeInstantCpuPercent(0L, 1_000_000_000L, 100L), 0.01);
    }

    @Test
    public void testProcStatusAndLimits() {
        String status = "Name:\tjava\nVmPeak:\t2048000 kB\nVmRSS:\t1024000 kB\nVmSwap:\t20480 kB\nThreads:\t42\n";
        Map<String, Long> nums = ProcStatParser.parseProcStatusNumbers(status);
        Assert.assertEquals(Long.valueOf(20480L), nums.get("VmSwap"));
        Assert.assertEquals(Long.valueOf(1024000L), nums.get("VmRSS"));

        String limits = "Limit                     Soft Limit           Hard Limit           Units\n"
                + "Max open files            65535                65535                files\n";
        long[] fd = ProcStatParser.parseMaxOpenFilesLimit(limits);
        Assert.assertEquals(65535L, fd[0]);
    }

    @Test
    public void testNetworkLsofSsAndFourDimensionalAggregation() {
        StringBuilder lsof = new StringBuilder();
        lsof.append("COMMAND   PID USER   FD   TYPE DEVICE SIZE/OFF NODE NAME\n");
        lsof.append("java    1000 app   50u  IPv6  0x1      0t0  TCP *:8080 (LISTEN)\n");
        for (int i = 0; i < 12; i++) {
            lsof.append("java    1000 app   6").append(i)
                    .append("u  IPv4  0x2      0t0  TCP 10.0.0.2:").append(50000 + i)
                    .append("->10.0.0.10:3306 (CLOSE_WAIT)\n");
        }
        lsof.append("java    1000 app   80u  IPv4  0x3      0t0  TCP 10.0.0.2:8080->10.0.0.20:40001 (ESTABLISHED)\n");
        lsof.append("java    1000 app   81u  IPv4  0x4      0t0  TCP 10.0.0.2:8080->10.0.0.20:40002 (ESTABLISHED)\n");

        List<NetworkConnectionItem> items = NetworkParser.parseLsof(lsof.toString());
        Assert.assertEquals(15, items.size());

        NetworkAnalysisResult res = NetworkParser.aggregate(1000L, "lsof", false, items);
        Assert.assertEquals(15, res.getTotalRawCount());
        Assert.assertEquals(12, res.getCountByState("CLOSE_WAIT"));
        Assert.assertEquals(1, res.getListenPortCount());
        Assert.assertEquals(2, res.getListenAggregates().get(0).getInboundEstablishedCount());
        // 按远端 IP:Port
        Assert.assertEquals("10.0.0.10:3306", res.getEndpointAggregates().get(0).getEndpoint());
        // 按远端 IP 汇总（10.0.0.10 12 条，10.0.0.20 2 条且涉及 2 个端口）
        Assert.assertEquals("10.0.0.10", res.getHostAggregates().get(0).getRemoteIp());
        Assert.assertEquals(2, res.getHostAggregates().get(1).getDistinctPortCount());
        Assert.assertFalse(res.getAlerts().isEmpty());

        // 验证 ss 只读按端口过滤
        String ssOut = "State Recv-Q Send-Q Local Address:Port Peer Address:Port\n"
                + "LISTEN 0 128 0.0.0.0:8080 0.0.0.0:*\n"
                + "ESTAB 0 0 10.0.0.2:8080 10.0.0.99:55111\n"
                + "ESTAB 0 0 10.0.0.2:9090 10.0.0.88:55222\n";
        List<NetworkConnectionItem> ssAll = NetworkParser.parseSs(ssOut, "TCP", -1);
        List<NetworkConnectionItem> filtered = NetworkParser.filterByPort(ssAll, Collections.singleton(8080));
        Assert.assertEquals(2, filtered.size());
    }
}
