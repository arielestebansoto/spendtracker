---
status: accepted
---

# The receipt queues are published to through `SqsTemplate`

Since ADR 0005 the listeners consume both receipt queues through Spring Cloud AWS's `SqsAsyncClient`, while `SqsReceiptQueuePublisher` kept its own `SqsClient`, built in `SqsConfig` from `app.sqs.region`. #206 moves every AWS client with a Spring Cloud AWS module to the library. Now the publisher sends through the library's `SqsTemplate`, so the backend has one SQS client instead of two.

The template's defaults were compared with the `SendMessage` call it replaces:

- **The body is the Spend id as plain text**, as before; the listeners parse it with `UUID.fromString`. The publisher sends `spendId.toString()`: the template would send a `UUID` payload as JSON, in quotes (`"\"7addd2d9-…\""`), which the listeners would drop as malformed. `SqsReceiptQueuePublisherTest` runs the real template over a mocked SQS client and checks the body.
- **The queue is given by its URL, so the template sends at once.** It looks a queue up (`GetQueueUrl`) only when given a name, and its default when that lookup finds no queue is to create one (`QueueNotFoundStrategy.CREATE`). With a URL neither happens: a wrong URL fails the send, as before. For a standard queue it reads no queue attributes either, so `sqs:SendMessage` is the only call (`docs/sqs-provisioning.md`).
- **Two message attributes are new**: `JavaType=java.lang.String` and `contentType=text/plain;charset=UTF-8`, which the template adds to every message. The listeners take the body as a `String` either way, and messages sent before the change, without them, are read the same.
- **Region and credentials**: the library's client uses the AWS SDK default chains, as the old one did. The region comes from `AWS_REGION`, which `app.sqs.region` also read, so that property is gone.
- **No timeout, as before.** The template's `send` waits for the result without a timeout of its own, and neither client sets an `apiCallTimeout`. Publishing for Enrichment runs inside the Extraction stage, so this is a gap in the stage's time budget (`docs/sqs-provisioning.md`) that predates this change.
- **Errors** come as the library's `MessagingOperationFailedException` instead of the SDK's exceptions. Both are `RuntimeException`s, which is what the callers catch.

## Considered Options

- **Keep the publisher's own `SqsClient`**: rejected. It is a second SQS client, configured separately from the one the listeners use.
- **Send the `UUID` and set a converter that writes it as plain text**: rejected. `toString()` at the one place that sends is simpler than changing the converter that the listeners share.
- **Turn off the type attribute** (`doNotSendPayloadTypeHeader()` on the shared converter): not needed. The attributes are harmless, and the listeners do not depend on them.

## Consequences

- No new dependency: `SqsTemplate` comes with `spring-cloud-aws-starter-sqs`, which ADR 0005 added.
- The publisher exists only while the library's SQS support is on (`spring.cloud.aws.sqs.enabled`, the same property and default as the library's). Tests turn it off, as before, and get a publisher from `TestQueueConfig` that sends nothing. `SqsConfigTest` checks both cases.
- No IAM change: `sqs:SendMessage`, as before.
