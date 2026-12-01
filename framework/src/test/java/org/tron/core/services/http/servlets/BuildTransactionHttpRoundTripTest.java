package org.tron.core.services.http.servlets;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.protobuf.ByteString;
import com.googlecode.jsonrpc4j.JsonRpcServer;
import com.googlecode.jsonrpc4j.ProxyUtil;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import javax.annotation.Resource;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.tron.api.GrpcAPI.Return;
import org.tron.common.BaseTest;
import org.tron.common.TestConstants;
import org.tron.common.crypto.ECKey;
import org.tron.common.utils.ByteArray;
import org.tron.core.Wallet;
import org.tron.core.capsule.AccountCapsule;
import org.tron.core.capsule.ContractCapsule;
import org.tron.core.config.args.Args;
import org.tron.core.services.NodeInfoService;
import org.tron.core.services.jsonrpc.JsonRpcErrorResolver;
import org.tron.core.services.jsonrpc.TronJsonRpc;
import org.tron.core.services.jsonrpc.TronJsonRpcImpl;
import org.tron.json.JSON;
import org.tron.json.JSONArray;
import org.tron.json.JSONObject;
import org.tron.protos.Protocol;
import org.tron.protos.Protocol.Transaction;
import org.tron.protos.contract.SmartContractOuterClass.SmartContract;

/**
 * The transaction returned by JSON-RPC buildTransaction must be accepted unchanged by the HTTP
 * transaction APIs, whatever address format the caller asked for.
 */
public class BuildTransactionHttpRoundTripTest extends BaseTest {

  private static final String OWNER_HEX = "abd4b9367799eaa3197fecb144eb71de1e049abc";
  private static final String CONTRACT_HEX = "9c3732e98ce0ddc921c29cd868adff213ad859b2";

  private static TronJsonRpcImpl tronJsonRpc;

  @Resource
  private Wallet wallet;

  @Resource
  private NodeInfoService nodeInfoService;

  @Resource
  private GetTransactionSignWeightServlet getTransactionSignWeightServlet;

  @Resource
  private GetTransactionApprovedListServlet getTransactionApprovedListServlet;

  static {
    Args.setParam(new String[] {"--output-directory", dbPath()}, TestConstants.TEST_CONF);
  }

  @Before
  public void init() {
    byte[] owner = ByteArray.fromHexString(Wallet.getAddressPreFixString() + OWNER_HEX);
    byte[] contract = ByteArray.fromHexString(Wallet.getAddressPreFixString() + CONTRACT_HEX);
    chainBaseManager.getAccountStore().put(owner, new AccountCapsule(
        ByteString.copyFromUtf8("owner"), ByteString.copyFrom(owner),
        Protocol.AccountType.Normal, 10_000_000_000L));
    chainBaseManager.getAccountStore().put(contract, new AccountCapsule(
        ByteString.copyFromUtf8("contract"), ByteString.copyFrom(contract),
        Protocol.AccountType.Contract, 0L));
    chainBaseManager.getContractStore().put(contract, new ContractCapsule(
        SmartContract.newBuilder()
            .setContractAddress(ByteString.copyFrom(contract))
            .setOriginAddress(ByteString.copyFrom(owner))
            .build()));
    if (tronJsonRpc == null) {
      tronJsonRpc = new TronJsonRpcImpl(nodeInfoService, wallet, dbManager);
    }
  }

  @AfterClass
  public static void closeJsonRpc() throws Exception {
    if (tronJsonRpc != null) {
      tronJsonRpc.close();
      tronJsonRpc = null;
    }
  }

  @Test
  public void testVisibleTriggerTransactionRoundTrips() throws Exception {
    JSONObject tx = buildTriggerTransaction(Boolean.TRUE);
    Assert.assertEquals(tx.toJSONString(), Boolean.TRUE, tx.getBoolean("visible"));
    Assert.assertTrue(tx.toJSONString(), firstContractValue(tx)
        .getString("owner_address").startsWith("T"));
    assertAcceptedByHttpApis(tx);
  }

  @Test
  public void testHexTriggerTransactionKeepsResponseShapeAndRoundTrips() throws Exception {
    for (Boolean visible : new Boolean[] {Boolean.FALSE, null}) {
      JSONObject tx = buildTriggerTransaction(visible);
      String label = "visible=" + visible + ": " + tx.toJSONString();
      Assert.assertFalse(label, tx.containsKey("visible"));
      Assert.assertEquals(label, Wallet.getAddressPreFixString() + OWNER_HEX,
          firstContractValue(tx).getString("owner_address"));
      assertAcceptedByHttpApis(tx);
    }
  }

  private JSONObject buildTriggerTransaction(Boolean visible) throws Exception {
    JsonObject args = new JsonObject();
    args.addProperty("from", "0x" + OWNER_HEX);
    args.addProperty("to", "0x" + CONTRACT_HEX);
    args.addProperty("data", "0x3ccfd60b");
    args.addProperty("gas", "0x100000");
    if (visible != null) {
      args.addProperty("visible", visible);
    }
    JsonArray params = new JsonArray();
    params.add(args);
    JsonObject request = new JsonObject();
    request.addProperty("jsonrpc", "2.0");
    request.addProperty("method", "buildTransaction");
    request.add("params", params);
    request.addProperty("id", 1);

    JsonRpcServer server = new JsonRpcServer(ProxyUtil.createCompositeServiceProxy(
        Thread.currentThread().getContextClassLoader(), new Object[] {tronJsonRpc},
        new Class[] {TronJsonRpc.class}, true));
    server.setErrorResolver(JsonRpcErrorResolver.INSTANCE);
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    server.handleRequest(new ByteArrayInputStream(request.toString().getBytes(UTF_8)), output);
    String body = output.toString("UTF-8");
    JSONObject response = JSON.parseObject(body);
    Assert.assertFalse(body, response.containsKey("error"));
    JSONObject tx = response.getJSONObject("result").getJSONObject("transaction");
    Assert.assertEquals(body, "TriggerSmartContract", tx.getJSONObject("raw_data")
        .getJSONArray("contract").getJSONObject(0).getString("type"));
    return tx;
  }

  private void assertAcceptedByHttpApis(JSONObject tx) throws Exception {
    String label = tx.toJSONString();
    String txId = tx.getString("txID");
    String rawDataHex = tx.getString("raw_data_hex");

    MockHttpServletResponse signWeightResponse = new MockHttpServletResponse();
    getTransactionSignWeightServlet.doPost(postRequest(tx), signWeightResponse);
    JSONObject signWeight = JSON.parseObject(signWeightResponse.getContentAsString());
    Assert.assertEquals(label, "NOT_ENOUGH_PERMISSION",
        signWeight.getJSONObject("result").getString("code"));
    assertSameTransaction(label, txId, rawDataHex, signWeight.getJSONObject("transaction"));

    MockHttpServletResponse approvedListResponse = new MockHttpServletResponse();
    getTransactionApprovedListServlet.doPost(postRequest(tx), approvedListResponse);
    JSONObject approvedList = JSON.parseObject(approvedListResponse.getContentAsString());
    Assert.assertNull(label, approvedList.getJSONObject("result").getString("code"));
    assertSameTransaction(label, txId, rawDataHex, approvedList.getJSONObject("transaction"));

    JSONObject signed = JSON.parseObject(tx.toJSONString());
    String signature = ByteArray.toHexString(ECKey.fromPrivate(BigInteger.ONE)
        .sign(ByteArray.fromHexString(txId)).toByteArray());
    signed.put("signature", JSONArray.parseArray("[\"" + signature + "\"]"));
    Wallet mockWallet = Mockito.mock(Wallet.class);
    Mockito.when(mockWallet.broadcastTransaction(Mockito.any(Transaction.class)))
        .thenReturn(Return.newBuilder().setResult(true).build());
    BroadcastServlet broadcastServlet = new BroadcastServlet();
    ReflectionTestUtils.setField(broadcastServlet, "wallet", mockWallet);
    MockHttpServletResponse broadcastResponse = new MockHttpServletResponse();
    broadcastServlet.doPost(postRequest(signed), broadcastResponse);
    JSONObject broadcast = JSON.parseObject(broadcastResponse.getContentAsString());
    Assert.assertEquals(label, Boolean.TRUE, broadcast.getBoolean("result"));
    Assert.assertEquals(label, txId, broadcast.getString("txid"));
    ArgumentCaptor<Transaction> captor = ArgumentCaptor.forClass(Transaction.class);
    Mockito.verify(mockWallet).broadcastTransaction(captor.capture());
    Assert.assertEquals(label, 1, captor.getValue().getRawData().getContractCount());
    Assert.assertEquals(label, 1, captor.getValue().getSignatureCount());
  }

  private static MockHttpServletRequest postRequest(JSONObject body) {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/");
    request.setContentType("application/json");
    request.setCharacterEncoding("UTF-8");
    request.setContent(body.toJSONString().getBytes(UTF_8));
    return request;
  }

  private static JSONObject firstContractValue(JSONObject tx) {
    return tx.getJSONObject("raw_data").getJSONArray("contract").getJSONObject(0)
        .getJSONObject("parameter").getJSONObject("value");
  }

  private static void assertSameTransaction(String label, String txId, String rawDataHex,
      JSONObject transactionExtention) {
    Assert.assertEquals(label, txId, transactionExtention.getString("txid"));
    JSONObject parsed = transactionExtention.getJSONObject("transaction");
    Assert.assertEquals(label, txId, parsed.getString("txID"));
    Assert.assertEquals(label, rawDataHex, parsed.getString("raw_data_hex"));
    Assert.assertEquals(label, 1,
        parsed.getJSONObject("raw_data").getJSONArray("contract").size());
  }
}
