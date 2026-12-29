package org.tron.core.services.jsonrpc;

import com.google.protobuf.ByteString;
import com.google.protobuf.Message;
import javax.annotation.Resource;
import org.junit.Assert;
import org.junit.Test;
import org.tron.common.BaseTest;
import org.tron.common.TestConstants;
import org.tron.common.utils.ByteArray;
import org.tron.core.Wallet;
import org.tron.core.capsule.BlockCapsule;
import org.tron.core.capsule.TransactionCapsule;
import org.tron.core.config.args.Args;
import org.tron.core.services.jsonrpc.types.TransactionResult;
import org.tron.protos.Protocol;
import org.tron.protos.contract.BalanceContract;
import org.tron.protos.contract.SmartContractOuterClass;

public class TransactionResultTest extends BaseTest {

  @Resource
  private Wallet wallet;

  private static final String OWNER_ADDRESS = "41548794500882809695a8a687866e76d4271a1abc";
  private static final String CONTRACT_ADDRESS = "A0B4750E2CD76E19DCA331BF5D089B71C3C2798548";

  // QUANTITY pattern from ethereum/execution-apis base-types schema (uint).
  private static final String QUANTITY_PATTERN = "^0x(0|[1-9a-f][0-9a-f]*)$";

  static {
    Args.setParam(new String[] {"-d", dbPath()}, TestConstants.TEST_CONF);
  }

  private static void assertQuantity(String value) {
    Assert.assertNotNull(value);
    Assert.assertTrue("not a valid QUANTITY: " + value, value.matches(QUANTITY_PATTERN));
  }

  @Test
  public void testBuildTransactionResultWithBlock() {
    SmartContractOuterClass.TriggerSmartContract.Builder builder2 =
        SmartContractOuterClass.TriggerSmartContract.newBuilder()
            .setOwnerAddress(ByteString.copyFrom(ByteArray.fromHexString(OWNER_ADDRESS)))
            .setContractAddress(ByteString.copyFrom(ByteArray.fromHexString(CONTRACT_ADDRESS)));
    TransactionCapsule transactionCapsule = new TransactionCapsule(builder2.build(),
        Protocol.Transaction.Contract.ContractType.TriggerSmartContract);
    Protocol.Transaction transaction = transactionCapsule.getInstance();
    BlockCapsule blockCapsule = new BlockCapsule(Protocol.Block.newBuilder().setBlockHeader(
        Protocol.BlockHeader.newBuilder().setRawData(Protocol.BlockHeader.raw.newBuilder()
            .setParentHash(ByteString.copyFrom(ByteArray.fromHexString(
                "0304f784e4e7bae517bcab94c3e0c9214fb4ac7ff9d7d5a937d1f40031f87b82")))
            .setNumber(9))).addTransactions(transaction).build());

    TransactionResult transactionResult = new TransactionResult(blockCapsule, 0, transaction,
        100, 1, wallet);
    Assert.assertEquals(transactionResult.getBlockNumber(), "0x9");
    Assert.assertEquals("0x5691531881bc44adbc722060d85fdf29265823db8e884b0d104fcfbba253cf11",
        transactionResult.getHash());
    Assert.assertEquals(transactionResult.getGasPrice(), "0x1");
    Assert.assertEquals(transactionResult.getGas(), "0x64");
    Assert.assertEquals("0x0", transactionResult.getNonce());
    assertQuantity(transactionResult.getNonce());
  }

  @Test
  public void testBuildTransactionResult() {
    SmartContractOuterClass.TriggerSmartContract.Builder builder2 =
        SmartContractOuterClass.TriggerSmartContract.newBuilder()
            .setOwnerAddress(ByteString.copyFrom(ByteArray.fromHexString(OWNER_ADDRESS)))
            .setContractAddress(ByteString.copyFrom(ByteArray.fromHexString(CONTRACT_ADDRESS)));
    TransactionCapsule transactionCapsule = new TransactionCapsule(builder2.build(),
        Protocol.Transaction.Contract.ContractType.TriggerSmartContract);

    TransactionResult transactionResult =
        new TransactionResult(transactionCapsule.getInstance(), wallet);
    Assert.assertEquals("0x5691531881bc44adbc722060d85fdf29265823db8e884b0d104fcfbba253cf11",
        transactionResult.getHash());
    Assert.assertEquals(transactionResult.getGasPrice(), "0x");
    Assert.assertEquals("0x0", transactionResult.getNonce());
    assertQuantity(transactionResult.getNonce());
  }

  @Test
  public void testContractCreationInputAndValue() {
    String bytecode = "608060405234801561001057600080fd5b50";
    Protocol.Transaction transaction = buildCreateTransaction(bytecode, 1_000_000L);

    for (TransactionResult result : buildResults(transaction)) {
      Assert.assertEquals("0x" + bytecode, result.getInput());
      Assert.assertEquals("0xf4240", result.getValue());
      Assert.assertNull(result.getTo());
    }
  }

  @Test
  public void testContractCreationWithEmptyBytecode() {
    for (TransactionResult result : buildResults(buildCreateTransaction("", 0L))) {
      Assert.assertEquals("0x", result.getInput());
      Assert.assertEquals("0x0", result.getValue());
    }
  }

  @Test
  public void testTriggerInputAndValue() {
    String data = "a9059cbb0000";
    Protocol.Transaction transaction = buildTransaction(
        SmartContractOuterClass.TriggerSmartContract.newBuilder()
            .setOwnerAddress(ByteString.copyFrom(ByteArray.fromHexString(OWNER_ADDRESS)))
            .setContractAddress(ByteString.copyFrom(ByteArray.fromHexString(CONTRACT_ADDRESS)))
            .setData(ByteString.copyFrom(ByteArray.fromHexString(data)))
            .setCallValue(5L)
            .build(),
        Protocol.Transaction.Contract.ContractType.TriggerSmartContract);

    for (TransactionResult result : buildResults(transaction)) {
      Assert.assertEquals("0x" + data, result.getInput());
      Assert.assertEquals("0x5", result.getValue());
    }
  }

  @Test
  public void testTransferInput() {
    Protocol.Transaction transaction = buildTransaction(
        BalanceContract.TransferContract.newBuilder()
            .setOwnerAddress(ByteString.copyFrom(ByteArray.fromHexString(OWNER_ADDRESS)))
            .setToAddress(ByteString.copyFrom(ByteArray.fromHexString(CONTRACT_ADDRESS)))
            .setAmount(7L)
            .build(),
        Protocol.Transaction.Contract.ContractType.TransferContract);

    for (TransactionResult result : buildResults(transaction)) {
      Assert.assertEquals("0x", result.getInput());
      Assert.assertEquals("0x7", result.getValue());
    }
  }

  private static Protocol.Transaction buildCreateTransaction(String bytecode, long callValue) {
    ByteString owner = ByteString.copyFrom(ByteArray.fromHexString(OWNER_ADDRESS));
    return buildTransaction(
        SmartContractOuterClass.CreateSmartContract.newBuilder()
            .setOwnerAddress(owner)
            .setNewContract(SmartContractOuterClass.SmartContract.newBuilder()
                .setOriginAddress(owner)
                .setBytecode(ByteString.copyFrom(ByteArray.fromHexString(bytecode)))
                .setCallValue(callValue))
            .build(),
        Protocol.Transaction.Contract.ContractType.CreateSmartContract);
  }

  private static Protocol.Transaction buildTransaction(Message contract,
      Protocol.Transaction.Contract.ContractType type) {
    return new TransactionCapsule(contract, type).getInstance();
  }

  private TransactionResult[] buildResults(Protocol.Transaction transaction) {
    BlockCapsule blockCapsule = new BlockCapsule(Protocol.Block.newBuilder().setBlockHeader(
        Protocol.BlockHeader.newBuilder().setRawData(
            Protocol.BlockHeader.raw.newBuilder().setNumber(9)))
        .addTransactions(transaction).build());
    return new TransactionResult[] {
        new TransactionResult(blockCapsule, 0, transaction, 100, 1, wallet),
        new TransactionResult(transaction, wallet)
    };
  }

}
