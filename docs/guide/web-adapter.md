# The Web Adapter variant

The default build is a Lambda custom runtime. `bootstrap` is an HTTP
client: it long-polls Lambda's Runtime API on
[jolt-lang/http-client](https://github.com/jolt-lang/http-client), runs the
handler and posts the result back. The web variant turns that around.
`bootstrap` is an HTTP server, [plumeria](https://github.com/jlt-commons/plumeria),
and AWS's [Lambda Web Adapter](https://github.com/awslabs/aws-lambda-web-adapter)
does the polling for it.

Both variants run the same handler (`net.b12n.lambda-mvp.handler/handle`),
so a `jolt bench` of each compares the two ways of getting an event into it.

## How it fits together

The adapter ships as a public layer. Attached to the function, it puts
`/opt/extensions/lambda-adapter` in place, and Lambda starts that as an
extension next to `bootstrap`. The extension waits until `GET /` on
`127.0.0.1:8080` answers, then takes events from the Runtime API and turns
each into an HTTP request. An event that isn't an HTTP request, such as
`aws lambda invoke --payload '{}'`, arrives as a `POST /events` carrying the
raw event, and the response body becomes the invoke's result. The request id
comes along in the `x-amzn-lambda-context` header.

`src/net/b12n/lambda_mvp/web.clj` is the whole server side: answer `GET /`
for the readiness check, run the handler on `POST /events`, and park the main
thread, since plumeria serves on fibers and `run-server` returns at once.

The adapter's README sets `AWS_LAMBDA_EXEC_WRAPPER=/opt/bootstrap` for zip
packages, but `provided.al2023` runs `bootstrap` directly and needs no
wrapper. With only the layer attached, the log of a cold invoke shows both
halves starting:

```
web: plumeria listening on 127.0.0.1:8080
EXTENSION	Name: lambda-adapter	State: Ready	Events: []
START RequestId: 311f4c38-f0ff-4c8c-be09-fd2f43ddb76e Version: $LATEST
```

## Running it

```sh
jolt probe:web                        # offline: plumeria on a free port, readiness + two events
LAMBDA_VARIANT=web jolt image         # dist/ now holds the web build
jolt deploy                           # creates lambda-mvp-jlt-web with the adapter layer
jolt invoke
jolt bench
jolt teardown                         # deletes lambda-mvp-jlt-web and its role
```

`jolt deploy`, `jolt invoke`, `jolt bench` and `jolt teardown` read
`dist/build-info.edn`, so they act on whichever variant `jolt image` built
last. The web variant's function is `lambda-mvp-jlt-web` (role
`lambda-mvp-jlt-web-role`), so deploying it never touches the runtime
variant's `lambda-mvp-jlt`. `LAMBDA_MVP_FUNCTION_NAME` still overrides
both. The layer is
`arn:aws:lambda:<region>:753240598075:layer:LambdaAdapterLayerArm64:30`, or
`LambdaAdapterLayerX86:30` for an x86_64 build, taken from the adapter's
README on 2026-12-06. Bump `adapter-layer-version` in
`script/build_info.clj` when a newer one comes out.

plumeria lives in a `:web` alias in `deps.edn`, and the Dockerfile builds
this variant with `joltc -A:web build`. Having plumeria in the top-level
`:deps` alone grew the runtime binary by about 800 KB, though nothing there
requires it. Its `:jolt/tree-shake` list stays at the top level, because
jolt v0.8.33 ignores one inside an alias, and without it `--closed-world`
gives up on plumeria's `requiring-resolve` calls and the binary nearly
doubles (27,984,784 bytes against 15,795,088).

The web variant has only been run against a real account, not LocalStack.

## How it compares

Both variants, jolt v0.8.33, `--closed-world --opt`, patched Chez,
`ap-southeast-2`, arm64, 2026-12-06, benched back to back, three runs per
tier with five warm samples each:

| Metric | runtime, 2048 MB | web, 2048 MB | runtime, 3008 MB | web, 3008 MB |
|---|---|---|---|---|
| Cold Init Duration (median of 3) | 387.9 ms | 495.0 ms | 295.1 ms | 526.2 ms |
| Cold Init Duration (range) | 293.0-400.6 ms | 401.8-507.9 ms | 294.7-385.0 ms | 485.4-538.1 ms |
| Cold Duration (median) | 2.7 ms | 3.1 ms | 2.6 ms | 3.2 ms |
| Warm Duration (min / median of medians / max) | 2.0 / 2.2 / 3.7 ms | 1.6 / 1.7 / 2.6 ms | 1.9 / 2.1 / 2.4 ms | 1.7 / 1.8 / 2.0 ms |
| Max Memory Used | 94-95 MB | 123-124 MB | 95 MB | 122-124 MB |

| Artifact | runtime | web |
|---|---|---|
| `dist/bootstrap` | 13,632,400 bytes | 15,795,088 bytes |
| `dist/lambda.zip` | 12,574,755 bytes | 14,159,419 bytes |

**Cold starts cost more on the web variant.** At 2048 MB its fastest cold
sample (401.8 ms) landed just above the runtime variant's slowest (400.6 ms),
and at 3008 MB the two ranges are further apart still. The medians put the web variant 100 to 230 ms behind. Some of that is
the adapter's own startup and its readiness check, which the runtime variant
doesn't have, and some is plumeria's server setup. An earlier web run the
same afternoon gave medians of 437 and 498 ms, so the size of the gap moves
from run to run, but its direction held both times.

**It holds about 28 MB more.** Max Memory Used counts the adapter
extension's process as well as `bootstrap`, so this isn't plumeria alone.

**Warm invokes are slightly faster on the web variant**, 1.7-1.8 ms
median against 2.1-2.2 ms. Why isn't measured here: the two variants differ
in both the HTTP client polling Lambda and the hop to the handler. The gap is
a few tenths of a millisecond, small enough that more runs could shrink it.

For this handler, which does almost nothing per event, the runtime variant
is the faster way to run jolt on Lambda. The web variant earns its cost when
the code is already an HTTP app, a Ring handler with routes and middleware,
since the adapter also turns API Gateway, function URL and ALB events into
ordinary requests.
