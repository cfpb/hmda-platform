package hmda.validation.rules.lar.quality._2027

import hmda.model.filing.lar.LarGenerators._
import hmda.model.filing.lar.LoanApplicationRegister
import hmda.validation.rules.EditCheck
import hmda.validation.rules.lar.LarEditCheckSpec
import hmda.model.filing.lar.enums.Conventional

class Q617Spec extends LarEditCheckSpec {
  override def check: EditCheck[LoanApplicationRegister] = Q617

  property(
    "Calculated loan-to-value ratio should not exceed Combined loan-to-value by more than 2 percentage points.") {
    forAll(larGen) { lar =>
      whenever(
        lar.loan.loanType != Conventional || lar.loan.combinedLoanToValueRatio == "NA" || lar.loan.combinedLoanToValueRatio == "Exempt" ||
          lar.property.propertyValue == "NA" || lar.property.propertyValue == "Exempt"
      ) {
        lar.mustPass
      }

      val appLar =
        lar.copy(loan =
          lar.loan.copy(loanType = Conventional, amount = 10.0, combinedLoanToValueRatio = "50.0"))
      appLar
        .copy(property = appLar.property.copy(propertyValue = "19.0"))
        .mustFail
      appLar
        .copy(property = appLar.property.copy(propertyValue = "19.5"))
        .mustPass
      appLar
        .copy(property = appLar.property.copy(propertyValue = "20.0"))
        .mustPass
      appLar
        .copy(property = appLar.property.copy(propertyValue = "21.0"))
        .mustPass
    }
  }

  property("Calculation should match number of digits reported in CLTV ratio") {
    forAll(larGen) { lar =>
      val appLar =
        lar.copy(
          loan = lar.loan.copy(loanType = Conventional, amount = 52.4, combinedLoanToValueRatio = "50"))
      appLar
        .copy(property = appLar.property.copy(propertyValue = "100.0"))
        .mustPass

      val roundLar =
        lar.copy(
          loan = lar.loan.copy(loanType = Conventional, amount = 52.5, combinedLoanToValueRatio = "50"))
      roundLar
        .copy(property = roundLar.property.copy(propertyValue = "100.0"))
        .mustFail

      val decLarAmount =
        lar.copy(loan = lar.loan.copy(loanType = Conventional, amount = 30))
      val decLar = decLarAmount
        .copy(property = roundLar.property.copy(propertyValue = "31"))

      decLar
        .copy(loan = decLar.loan.copy(combinedLoanToValueRatio = "94.77"))
        .mustPass
      decLar
        .copy(loan = decLar.loan.copy(combinedLoanToValueRatio = "94.7"))
        .mustFail
    }
  }

  property(
    "Calculation should not differentiate between a whole number and a whole number with .0") {
    forAll(larGen) { lar =>
      val failLar =
        lar.copy(
          loan =
            lar.loan.copy(loanType = Conventional, amount = 55402.5, combinedLoanToValueRatio = "55.0"))
      failLar
        .copy(property = failLar.property.copy(propertyValue = "100000.0"))
        .mustPass
      val passLar =
        lar.copy(
          loan =
            lar.loan.copy(loanType = Conventional, amount = 55402.5, combinedLoanToValueRatio = "55"))
      passLar
        .copy(property = passLar.property.copy(propertyValue = "100000.0"))
        .mustPass
    }
  }
}
