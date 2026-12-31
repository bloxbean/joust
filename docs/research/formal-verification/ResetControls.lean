import SecurityProperty
namespace ResetControls
open CardanoLedgerApi.V3
open JulcGenerated.UserProperty
open PlutusCore.Data (Data)
open PlutusCore.ByteString (ByteString)

def ref : TxOutRef := ⟨"tx", 0⟩
def input (datum : CardanoLedgerApi.V2.OutputDatum) : TxInInfo :=
  ⟨ref, ⟨⟨.ScriptCredential "script", none⟩, [], datum, none⟩⟩
def test (inputs : List TxInInfo) (signers : List ByteString)
    (redeemer : Data := .Constr 1 []) : Bool :=
  let tx : TxInfo := ⟨inputs, [], [], 1, [], [], [], Data.Constr 0 [], signers, [], [],
    "tx", [], [], Data.Constr 1 [], Data.Constr 1 []⟩
  dslGuarantee_counter_reset_owner ⟨tx, redeemer, .SpendingScript ref none⟩
def valid := input (.OutputDatum (.Constr 0 [.I 3, .B "owner"]))
example : test [valid] ["owner"] = true := by native_decide
example : test [valid] ["other"] = false := by native_decide
example : test [valid] [] = false := by native_decide
example : test [valid] [] (.Constr 0 [.I 5]) = true := by native_decide
example : test [] ["owner"] = false := by native_decide
example : test [input .NoOutputDatum] ["owner"] = false := by native_decide
example : test [input (.OutputDatumHash "hash")] ["owner"] = false := by native_decide
example : test [input (.OutputDatum (.Constr 1 [.I 3, .B "owner"]))] ["owner"] = false := by native_decide
example : test [input (.OutputDatum (.Constr 0 [.I 3]))] ["owner"] = false := by native_decide
example : test [input (.OutputDatum (.Constr 0 [.I 3, .I 4]))] ["owner"] = false := by native_decide
example : test [valid, valid] [] = true := by native_decide
end ResetControls
