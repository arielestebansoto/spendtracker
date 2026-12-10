---
status: accepted
---

# Enrichment calls Bedrock through Spring AI, and reads the answer with its structured output

Enrichment called Bedrock with the AWS SDK's `InvokeModel`. The request body was Amazon Nova's own format, built by hand (`BedrockRequest`: `messages`, `inferenceConfig`), and the answer was read by hand too: the tokens from Nova's `usage` block, then the model's JSON field by field (`parseClassificationJson`). Another model family would have needed a different body and a different parser. Spring AI is the usual way to call a model from a Spring app: one `ChatClient` for every provider, configured with properties.

A spike (#158) moved Enrichment to Spring AI in two steps and compared each step with the SDK on the same three dev Receipts.

**1. The call.** `spring-ai-starter-model-bedrock-converse` auto-configures a `ChatModel` on Bedrock's Converse API, which takes one request format for every model on Bedrock. `BedrockClassificationService` builds a `ChatClient` from it and reads the text, the tokens, the finish reason and the request id from the `ChatResponse`. The model, `max-tokens` and `temperature` moved to `spring.ai.bedrock.converse.chat.*`. The 45 s cap on a whole call, retries included, moved to `spring.ai.bedrock.aws.timeout`, which Spring AI passes to the SDK client as its `apiCallTimeout`, so Enrichment still fits in the claim lease ("Timeouts are sized together" in `docs/architecture.md`). The project's own `BedrockRuntimeClient` bean and `BedrockProperties` are gone.

**2. The answer.** A `BeanOutputConverter<ClassifiedSpend>` generates a JSON Schema from the record. Its format text, with that schema, is appended to the prompt, and its `convert()` maps the model's JSON to `ClassifiedSpend`, replacing `parseClassificationJson`. The record, not a parser, now says what the model must return:

- **Amounts written as text.** The model sometimes writes an amount as text despite the schema. Jackson rejects `"$40.000,00"` and reads the Argentine `"40.000"` as forty, silently. `AmountDeserializer`, a Jackson 3 deserializer on both `amount` fields, keeps the rules the old parser had and returns null, with a `bedrock_amount_unreadable` warning, for anything it cannot read for sure. The annotation must be Jackson 3's (`tools.jackson`): Spring AI's converter ignores Jackson 2's without an error.
- **The date may be missing.** The schema makes every field required by default, while the prompt asks for a null date when the Receipt shows none. `@JsonProperty(required = false)` takes the date out of the required list, and `ClassifiedSpendTest` checks the list.
- **Items without an amount** are dropped after converting, as before: they cannot be saved and must not cost the Spend its total.
- **The answer is converted by hand**, not with `ChatClient`'s `entity()` or `responseEntity()`. Those throw when the JSON does not fit and lose the `ChatResponse`, so a bad answer would record no tokens and keep no `raw_response`. Here a failed conversion is caught: the Spend comes back empty, Enrichment fails it as before, and the tokens and the answer are kept.

Reclassify, the category-only Enrichment, was removed first (#208), so there is one prompt and one schema.

Checked in dev with `amazon.nova-micro-v1:0` at temperature 0, on the same three Receipts:

| Receipt | Version | Amount | Date | Category | Items | Input tokens | Output tokens | Latency |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| JUMBO | SDK, 3 runs | 10653.99 | 2026-10-25 | Comida | 2 | 1326 | 128–130 | 1.02–1.14 s |
| JUMBO | Spring AI call | 10653.99 | 2026-10-25 | Comida | 2 | 1326 | 134 | 0.78 s |
| ECO Supermercados | SDK, 2 runs | 30305.51 | 2026-10-25 | Comida | 10 | 1528 | 354 | 1.47–1.55 s |
| ECO Supermercados | Spring AI call | 30305.51 | 2026-10-25 | Comida | 10 | 1528 | 354 | 1.72 s |
| ECO Supermercados | Spring AI call and structured output | 30305.51 | 2026-10-25 | Comida | 10 | 1857 | 348 | 1.75 s |
| Ferretería | SDK | 6000 | 2026-10-19 | Otros | 1 | 872 | 83 | 1.00 s |
| Ferretería | Spring AI call | 6000 | 2026-10-19 | Otros | 1 | 872 | 83 | 0.99 s |
| Ferretería | Spring AI call and structured output, 3 runs | 6000 | 2026-10-19 | Otros | 1 | 1201–1204 | 77–94 | 0.71–1.18 s |

The call alone changes nothing: same fields, same tokens, latency within the spread of the SDK runs. Structured output returns the same fields for about 330 more input tokens per Receipt, the format text. Only the wording of the description varies, as it already did between SDK runs. JUMBO was not run again with structured output.

The JUMBO Receipt also shows an error that every version makes: the item printed `15.955,00` comes back as the JSON number `15.955`, 1000 times too small. A valid number cannot be caught by the deserializer. It is recorded as a case for the AI evals (#99).

## Considered Options

- **Keep `InvokeModel` with the hand-built Nova body**: rejected. It works, but the request and the answer are tied to one model family, and the project maintains the parsing that a standard library already does.
- **The SDK's Converse API without Spring AI**: rejected. It removes the model-specific body, but the tokens, the answer and the timeouts would still be mapped by hand.
- **Spring AI for the call, the hand-written parser for the answer**: rejected. Half of the work would stay hand-written, and the schema the model is told about would live in the prompt text, apart from the record it fills.
- **Switch between the SDK and Spring AI with a property**: rejected. Two paths to keep working for a choice that the comparison settles.
- **Native structured output** (`useProviderStructuredOutput()`, Converse's `outputConfig`): not tried. Bedrock would enforce the schema instead of the prompt asking for it, and it may cost fewer tokens than the format text. Worth measuring with the evals (#99).

## Consequences

- A new dependency, `spring-ai-starter-model-bedrock-converse`, with its BOM, `spring-ai-bom` (2.0.3). Spring AI 2.0 targets Spring Boot 4.1 (#205) and 2.1 targets Boot 4.2, so it is upgraded together with Boot. `software.amazon.awssdk:bedrockruntime` is no longer declared: it comes with the starter, and the Spring Cloud AWS BOM sets its version (2.57.0; Spring AI is built against 2.55.14).
- Spring AI's region and credentials come from Spring Cloud AWS's beans, which win over its own (`@ConditionalOnMissingBean`). Both use the AWS default chains, like every other client (`docs/aws-iam.md`). No IAM change: `bedrock:InvokeModel` also authorizes Converse.
- Tests turn the chat model off with `spring.ai.model.chat: none`, because its auto-configuration needs an AWS region at startup. `BedrockClassificationServiceTest` mocks the `ChatModel` and builds a real `ChatClient` on it, so the prompt, the conversion and the tokens are tested together.
- About 330 more input tokens per Receipt count against the AI quota. With 100,000 Bedrock input tokens a month, a user can process about 53 to 83 Receipts of these sizes instead of 65 to 114.
- Textract is not a generative model and stays on the AWS SDK: Spring AI does not cover it.
- `raw_response` now keeps the model's text, the finish reason, the tokens and the Bedrock request id, instead of Nova's whole response body.
