package org.tron.core.jsonrpc;

import com.google.protobuf.ByteString;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import org.junit.Assert;
import org.junit.Test;
import org.tron.common.BaseMethodTest;
import org.tron.common.crypto.ECKey;
import org.tron.common.utils.ByteArray;
import org.tron.common.utils.Sha256Hash;
import org.tron.common.utils.Utils;
import org.tron.consensus.dpos.DposSlot;
import org.tron.core.Wallet;
import org.tron.core.capsule.AccountCapsule;
import org.tron.core.capsule.BlockCapsule;
import org.tron.core.capsule.WitnessCapsule;
import org.tron.core.consensus.ConsensusService;
import org.tron.core.db.BlockGenerate;
import org.tron.core.db2.core.Chainbase.Cursor;
import org.tron.core.services.NodeInfoService;
import org.tron.core.services.jsonrpc.JsonRpcApiUtil;
import org.tron.core.services.jsonrpc.TronJsonRpcImpl;
import org.tron.core.services.jsonrpc.types.BlockResult;
import org.tron.protos.Protocol.Account;
import org.tron.protos.Protocol.Block;

public class JsonRpcSolidityFinalizedTagTest extends BaseMethodTest {

  private static final int WITNESS_COUNT = 5;
  private static final int BLOCK_COUNT = 60;
  private static final long START_TIME = 1533529947000L;
  private static final long BLOCK_INTERVAL = 3000L;

  private final BlockGenerate blockGenerate = new BlockGenerate();
  private final Map<ByteString, String> privateKeys = new HashMap<>();
  private DposSlot dposSlot;

  @Override
  protected void afterInit() {
    BlockGenerate.setManager(dbManager);
    dposSlot = context.getBean(DposSlot.class);
    context.getBean(ConsensusService.class).start();
  }

  @Test
  public void finalizedMatchesLatestOnSolidityView() throws Exception {
    produceBlocks();
    Wallet wallet = context.getBean(Wallet.class);

    long headLatest = JsonRpcApiUtil.parseBlockTag("latest", wallet);
    long headFinalized = JsonRpcApiUtil.parseBlockTag("finalized", wallet);
    Assert.assertEquals(chainBaseManager.getDynamicPropertiesStore().getLatestSolidifiedBlockNum(),
        headFinalized);
    // several witnesses are needed so that solidification trails the head
    Assert.assertTrue(headFinalized < headLatest);

    long solidityLatest;
    long solidityFinalized;
    BlockResult latestBlock;
    BlockResult finalizedBlock;
    try (TronJsonRpcImpl jsonRpc = new TronJsonRpcImpl(
        context.getBean(NodeInfoService.class), wallet, dbManager)) {
      dbManager.setCursor(Cursor.SOLIDITY);
      solidityLatest = JsonRpcApiUtil.parseBlockTag("latest", wallet);
      solidityFinalized = JsonRpcApiUtil.parseBlockTag("finalized", wallet);
      latestBlock = jsonRpc.ethGetBlockByNumber("latest", false);
      finalizedBlock = jsonRpc.ethGetBlockByNumber("finalized", false);
    } finally {
      dbManager.resetCursor();
    }

    Assert.assertTrue(solidityLatest > 0);
    Assert.assertTrue(solidityLatest <= headFinalized);
    Assert.assertEquals(solidityLatest, solidityFinalized);
    Assert.assertEquals(ByteArray.toJsonHex(solidityLatest), latestBlock.getNumber());
    Assert.assertEquals(latestBlock.getHash(), finalizedBlock.getHash());
  }

  private void produceBlocks() throws Exception {
    chainBaseManager.getWitnessScheduleStore().saveActiveWitnesses(new ArrayList<>());
    ByteString first = addWitness();
    Block block = blockGenerate.getSignedBlock(first, START_TIME,
        ByteArray.fromHexString(privateKeys.get(first)));
    dbManager.pushBlock(new BlockCapsule(block));
    for (int i = 1; i < WITNESS_COUNT; i++) {
      addWitness();
    }

    for (int i = 1; i <= BLOCK_COUNT; i++) {
      long time = START_TIME + BLOCK_INTERVAL * i;
      ByteString witness = dposSlot.getScheduledWitness(dposSlot.getSlot(time));
      BlockCapsule blockCapsule = new BlockCapsule(
          chainBaseManager.getDynamicPropertiesStore().getLatestBlockHeaderNumber() + 1,
          Sha256Hash.wrap(chainBaseManager.getDynamicPropertiesStore()
              .getLatestBlockHeaderHash().getByteString()),
          time, witness);
      blockCapsule.generatedByMyself = true;
      blockCapsule.setMerkleRoot();
      blockCapsule.sign(ByteArray.fromHexString(privateKeys.get(witness)));
      dbManager.pushBlock(blockCapsule);
    }
  }

  private ByteString addWitness() {
    ECKey ecKey = new ECKey(Utils.getRandom());
    ByteString address = ByteString.copyFrom(ecKey.getAddress());
    chainBaseManager.getWitnessStore().put(address.toByteArray(), new WitnessCapsule(address));
    chainBaseManager.addWitness(address);
    chainBaseManager.getAccountStore().put(address.toByteArray(),
        new AccountCapsule(Account.newBuilder().setAddress(address).build()));
    privateKeys.put(address, ByteArray.toHexString(ecKey.getPrivKey().toByteArray()));
    return address;
  }
}
