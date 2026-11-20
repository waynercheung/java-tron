package org.tron.core.jsonrpc;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.googlecode.jsonrpc4j.JsonRpcBasicServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.tron.common.entity.NodeInfo;
import org.tron.common.entity.PeerInfo;
import org.tron.common.utils.ByteArray;
import org.tron.core.Wallet;
import org.tron.core.db.Manager;
import org.tron.core.net.peer.PeerConnection;
import org.tron.core.net.peer.PeerManager;
import org.tron.core.net.peer.TronState;
import org.tron.core.services.NodeInfoService;
import org.tron.core.services.jsonrpc.TronJsonRpc;
import org.tron.core.services.jsonrpc.TronJsonRpcImpl;
import org.tron.protos.Protocol.Block;
import org.tron.protos.Protocol.BlockHeader;

public class EthSyncingStatusTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final long HEAD_NUM = 1000L;
  private static final long BEGIN_SYNC_NUM = 900L;
  private static final long BLOCK_INTERVAL_MS = 3000L;

  private final List<PeerConnection> peers = new ArrayList<>();
  private MockedStatic<PeerManager> peerManager;
  private NodeInfoService nodeInfoService;
  private Wallet wallet;
  private TronJsonRpcImpl tronJsonRpc;
  private JsonRpcBasicServer server;
  private long headTimestamp;

  @Before
  public void setUp() {
    peerManager = mockStatic(PeerManager.class);
    peerManager.when(PeerManager::getPeers).thenAnswer(invocation -> new ArrayList<>(peers));

    nodeInfoService = mock(NodeInfoService.class);
    when(nodeInfoService.getNodeInfo()).thenAnswer(invocation -> buildNodeInfo());
    wallet = mock(Wallet.class);
    tronJsonRpc = new TronJsonRpcImpl(nodeInfoService, wallet, mock(Manager.class));
    server = new JsonRpcBasicServer(MAPPER, tronJsonRpc, TronJsonRpc.class);
    setHead(System.currentTimeMillis() - 60_000L);
  }

  @After
  public void tearDown() {
    peerManager.close();
    tronJsonRpc.close();
  }

  @Test
  public void testNoPeersReturnsFalse() throws Exception {
    assertFalseResult(ethSyncing());
  }

  @Test
  public void testHandshakingPeerReturnsFalse() throws Exception {
    addPeer(TronState.INIT);
    assertFalseResult(ethSyncing());
  }

  @Test
  public void testSyncCompletedPeerReturnsFalse() throws Exception {
    addPeer(TronState.SYNC_COMPLETED);
    assertFalseResult(ethSyncing());
  }

  @Test
  public void testSyncingPeerReturnsProgress() throws Exception {
    addPeer(TronState.SYNC_COMPLETED);
    addPeer(TronState.SYNCING);

    long before = System.currentTimeMillis();
    JsonNode result = ethSyncing();
    long after = System.currentTimeMillis();

    Assert.assertTrue(result.isObject());
    Assert.assertEquals(ByteArray.toJsonHex(BEGIN_SYNC_NUM),
        result.get("startingBlock").asText());
    Assert.assertEquals(ByteArray.toJsonHex(HEAD_NUM), result.get("currentBlock").asText());
    long highest = ByteArray.jsonHexToLong(result.get("highestBlock").asText());
    Assert.assertTrue(highest >= HEAD_NUM + (before - headTimestamp) / BLOCK_INTERVAL_MS);
    Assert.assertTrue(highest <= HEAD_NUM + (after - headTimestamp) / BLOCK_INTERVAL_MS);
  }

  @Test
  public void testSyncingPeerReturnsProgressWhenEstimateEqualsHead() throws Exception {
    setHead(System.currentTimeMillis() + 60_000L);
    addPeer(TronState.SYNCING);

    JsonNode result = ethSyncing();
    Assert.assertTrue(result.isObject());
    Assert.assertEquals(ByteArray.toJsonHex(HEAD_NUM), result.get("currentBlock").asText());
    Assert.assertEquals(ByteArray.toJsonHex(HEAD_NUM), result.get("highestBlock").asText());
  }

  private void setHead(long timestamp) {
    headTimestamp = timestamp;
    Block block = Block.newBuilder().setBlockHeader(BlockHeader.newBuilder()
        .setRawData(BlockHeader.raw.newBuilder().setNumber(HEAD_NUM).setTimestamp(timestamp)))
        .build();
    when(wallet.getNowBlock()).thenReturn(block);
  }

  private void addPeer(TronState state) {
    PeerConnection peer = mock(PeerConnection.class);
    when(peer.getTronState()).thenReturn(state);
    when(peer.isNeedSyncFromPeer()).thenReturn(state != TronState.SYNC_COMPLETED);
    peers.add(peer);
  }

  private NodeInfo buildNodeInfo() {
    List<PeerInfo> peerInfos = new ArrayList<>();
    for (PeerConnection peer : PeerManager.getPeers()) {
      PeerInfo peerInfo = new PeerInfo();
      peerInfo.setNeedSyncFromPeer(peer.isNeedSyncFromPeer());
      peerInfos.add(peerInfo);
    }
    return new NodeInfo().setPeerList(peerInfos).setBeginSyncNum(BEGIN_SYNC_NUM);
  }

  private JsonNode ethSyncing() throws Exception {
    String request = "{\"jsonrpc\":\"2.0\",\"method\":\"eth_syncing\",\"params\":[],\"id\":1}";
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    server.handleRequest(
        new ByteArrayInputStream(request.getBytes(StandardCharsets.UTF_8)), output);
    JsonNode response = MAPPER.readTree(output.toByteArray());
    Assert.assertNull(response.get("error"));
    return response.get("result");
  }

  private static void assertFalseResult(JsonNode result) {
    Assert.assertTrue(result.isBoolean());
    Assert.assertFalse(result.asBoolean());
  }
}
