package org.tron.core.jsonrpc;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.tron.core.Wallet;
import org.tron.core.db.Manager;
import org.tron.core.net.peer.PeerConnection;
import org.tron.core.net.peer.PeerManager;
import org.tron.core.services.NodeInfoService;
import org.tron.core.services.jsonrpc.TronJsonRpcImpl;

public class NetPeerStatusTest {

  private final List<PeerConnection> peers = new ArrayList<>();
  private final AtomicInteger activePeersCount = new AtomicInteger(0);
  private MockedStatic<PeerManager> peerManager;
  private NodeInfoService nodeInfoService;
  private TronJsonRpcImpl tronJsonRpc;

  @Before
  public void setUp() {
    peerManager = mockStatic(PeerManager.class);
    peerManager.when(PeerManager::getPeers).thenAnswer(invocation -> new ArrayList<>(peers));
    peerManager.when(PeerManager::getActivePeersCount).thenReturn(activePeersCount);

    nodeInfoService = mock(NodeInfoService.class);
    tronJsonRpc = new TronJsonRpcImpl(nodeInfoService, mock(Wallet.class), mock(Manager.class));
  }

  @After
  public void tearDown() {
    peerManager.close();
    tronJsonRpc.close();
  }

  @Test
  public void testPeerCountReadsPeerManager() {
    Assert.assertEquals("0x0", tronJsonRpc.getPeerCount());

    peers.add(mock(PeerConnection.class));
    peers.add(mock(PeerConnection.class));
    peers.add(mock(PeerConnection.class));
    Assert.assertEquals("0x3", tronJsonRpc.getPeerCount());

    verifyNoInteractions(nodeInfoService);
  }

  @Test
  public void testListeningReadsActivePeersCount() {
    Assert.assertFalse(tronJsonRpc.isListening());

    activePeersCount.set(1);
    Assert.assertTrue(tronJsonRpc.isListening());

    activePeersCount.set(5);
    Assert.assertTrue(tronJsonRpc.isListening());

    verifyNoInteractions(nodeInfoService);
  }
}
