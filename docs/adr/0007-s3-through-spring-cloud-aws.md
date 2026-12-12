---
status: accepted
---

# S3 through Spring Cloud AWS's `S3Template`

`S3StorageConfig` built its own `S3Client`, and `S3StorageService` called it with the AWS SDK's request builders. #206 moves the backend to Spring Cloud AWS wherever the library has a module, as the queue listeners did (ADR 0005). That way the backend works with AWS one way, and the project builds experience with the library. Now `spring-cloud-aws-starter-s3` builds the `S3Client`, and `S3StorageService` uses the library's `S3Template` for all four operations: upload, read, delete one Receipt, and delete all of a user's Receipts.

The client is set up to behave like the one it replaces:

- **Region and credentials**: the AWS SDK default chains, as before. The region comes from `AWS_REGION`, which `app.storage.s3.region` also read, so that property is gone. The credentials come from the `.env` key in dev and the instance role in prod (`docs/aws-iam.md`).
- **Retries and S3 settings**: the SDK defaults, as before. The library sets none of its `spring.cloud.aws.s3.*` options unless they are configured.
- **The 10 s `apiCallTimeout` is not a library default**, and Extraction's time budget depends on it (`docs/sqs-provisioning.md`). An `S3ClientCustomizer` adds it. It copies the override configuration the library already set (its user agent) and adds the timeout. The SDK's lambda form, `overrideConfiguration(c -> ...)`, would replace that configuration; `S3StorageConfigTest` checks both.
- **The client always exists.** The old client was created only when `app.storage.s3.bucket-name` was set, but the app could not start without one anyway: the services that store Receipts need it, and the error named a missing bean. Now `S3Properties` validates the bucket name at startup (`@NotBlank`), so a missing `S3_BUCKET_NAME` still stops the app, with an error that names the property. The `@ConditionalOnBean` on `S3StorageService` and `SpendReceiptStorageService` is gone.

The operations, compared with the SDK calls they replace:

- **Upload** (`upload`): the library copies the file into an in-memory buffer and sends it with one `PutObject` when the copy ends. The SDK code streamed it from the request instead. So each upload holds one more copy of the Receipt in the 256 MB heap: at most 5 MB, and usually much less, since the browser compresses it. The library switches to a multipart upload only above 5 MB, which a Receipt never is. The content type is still the one the app detected. Errors come as Spring Cloud AWS's `S3Exception` instead of the SDK's; nothing catches either.
- **Read** (`download`): returns an `S3Resource` that calls S3 only when it is read. `load` reads it at once, so it is one `GetObject`, as before, and its errors stay in `load`. Handing the `S3Resource` to the controller instead would make two calls per view (`HeadObject` for the length, then `GetObject`) and move the S3 errors outside the code that handles them.
- **Delete one** (`deleteObject`): the same `DeleteObject` call.
- **Delete all of a user's Receipts** (`listObjects`, then `deleteObject` for each), when an account is deleted. `listObjects` makes one `ListObjectsV2` call, so it returns at most 1000 keys, and the template has no batch delete. `deleteDirectory` lists, deletes each key, and lists again until the prefix is empty, so nothing is left behind at any size. But it makes one call per Receipt, where the SDK code deleted up to 1000 per `DeleteObjects` call. With today's accounts it takes well under a second; #225 decides what to do for large ones.

## Considered Options

- **Keep the hand-built client**: rejected. #206 moves every AWS client with a Spring Cloud AWS module to the library.
- **The library's `S3Client` without `S3Template`**: the library builds and configures the client, and `S3StorageService` keeps the SDK calls. One API, no extra copy on upload, and batch deletes. Rejected: the point of #206 is to work with S3 through the library's API. Its costs above are small at this volume, and the one that grows with an account's size has its own issue (#225).
- **`S3Template`, with the `S3Client` only for deleting an account**: it keeps the batch delete, but mixes two APIs in one class for a case no account is near today. Left to #225.

## Consequences

- A new dependency, `spring-cloud-aws-starter-s3`, versioned by the same BOM as the SQS starter. It adds only `spring-cloud-aws-s3`: no CRT client, transfer manager or encryption client.
- The library also creates an `S3Presigner`, and `S3Template` signs URLs (`createSignedGetURL`, `createSignedPutURL`): what #187 needs.
- The library's client needs a region to be created. Tests set `spring.cloud.aws.region.static`; they never call S3.
- No IAM change: the same S3 actions (`s3:PutObject`, `s3:GetObject`, `s3:DeleteObject`, `s3:ListBucket`).
