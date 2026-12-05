---
status: accepted
---

# Extraction reads every Receipt with DetectDocumentText, not AnalyzeExpense

Extraction used `AnalyzeExpense` first and `DetectDocumentText` only as a fallback when `AnalyzeExpense` returned no text at all. `AnalyzeExpenseTextractStrategy` builds the raw text from the fields `AnalyzeExpense` recognizes (summary fields and line items) and drops the rest of the document.

A screenshot of a bank transfer showed the problem. `AnalyzeExpense` found the amount's label but read only the cents (`Enviaste: 00`), because the app shows the cents apart from the integer part. The real amount was not in any field, so it never reached Enrichment, Bedrock returned no amount, and the Spend failed on every attempt and every Retry. Read with `DetectDocumentText`, the same image gives every line, amount included (`$40.000` and `00`), and Bedrock returns the right amount.

Enrichment already interprets the whole Receipt in one Bedrock call: amount, date, description, items and Category. A second interpreter in front of it adds a way to lose data that the model cannot recover. So Extraction now reads every Receipt with `DetectDocumentText` and gives the model all of its text.

`AnalyzeExpense` is turned off by setting its global and per-user quotas to 0 (`app.ai-usage` in `application.yml`). `AiUsageService` then picks `DetectDocumentText` for every Receipt. The code stays: a later feature that details a Spend's items may use `AnalyzeExpense` again, on purpose and for that job.

## Considered Options

- **Keep `AnalyzeExpense` and append the full text from its `blocks()` to the raw text**: rejected. It fixes the lost amount, but keeps paying the `AnalyzeExpense` price and its smaller quota for a structure the model rebuilds anyway.
- **Fall back to `DetectDocumentText` when the `AnalyzeExpense` text has no usable amount**: rejected. It needs a second paid Textract call and a rule for "usable amount" that would be wrong in its own ways.
- **Remove `AnalyzeExpense` from the code**: postponed. It touches the quota tables, the API and the Settings page, and `AnalyzeExpense` may come back for item details.

## Consequences

- Each user can read 100 Receipts a month, all with `DetectDocumentText`, instead of 10 with `AnalyzeExpense` and then up to 100 with `DetectDocumentText`. Every page is now the cheaper one.
- `DetectDocumentText` does not group an item with its price. On a long ticket the model has to pair them from the text, so items may be less precise than with `AnalyzeExpense`. The total and the date, which matter most, are in the text either way. This was checked by hand on a few Receipts only; there are no evals yet.
- The raw text is longer, so Enrichment uses a few hundred more Bedrock input tokens per Receipt.
- While the `AnalyzeExpense` quota is 0, the fallback in `ReceiptExtractionService` never runs, and Settings hides the `AnalyzeExpense` usage row.
- To turn `AnalyzeExpense` back on, raise its quotas. Anything that brings it back as the first strategy must keep the full text, or this failure returns.
