# Build the jolt Lambda bootstrap on Amazon Linux 2023 -- the same OS as the
# provided.al2023 execution environment, so the binary links its glibc (2.34).
# Jolt's prebuilt Linux binary needs glibc >= 2.35, hence the from-source build
# (Chez recipe mirrored from jolt's own CI, .github/workflows/tests.yml).
#
#   docker build --target export --output dist .
#
# emits dist/bootstrap and dist/lambda.zip for `aws lambda create-function
# --runtime provided.al2023`.

# Overridable for restricted networks: pre-load an image (e.g. via `crane pull`
# + `docker load` + `docker tag ... my-local/amazonlinux:2023`) and pass
# --build-arg BASE_IMAGE=my-local/amazonlinux:2023. Docker Hub's official
# `amazonlinux:2023` is the same image and often gets through a proxy that
# refuses public.ecr.aws: `BASE_IMAGE=amazonlinux:2023 jolt image`.
ARG BASE_IMAGE=public.ecr.aws/amazonlinux/amazonlinux:2023
FROM ${BASE_IMAGE} AS build

# Overridable so a collaborator can reproduce a jolt-version cold/warm
# boot-time comparison -- see docs/guide/cold-warm-boot.md:
#   JOLT_VERSION=0.8.27 jolt image && jolt deploy && jolt bench
#   JOLT_VERSION=0.8.33 jolt image && jolt deploy && jolt bench
ARG JOLT_VERSION=0.8.33
ARG CHEZ_VERSION=10.4.1
# 1 applies jolt's own Chez kernel patches (jolt's ci/apply-chez-patches.sh,
# present from v0.8.10 on), the Chez its CI and release binaries are built
# with. 0 builds stock Chez, which jolt still supports at the stock cost.
ARG CHEZ_PATCHES=1

# patch and diffutils (cmp): jolt's ci/apply-chez-patches.sh needs both.
RUN dnf install -y gcc gcc-c++ make git zip tar gzip findutils patch diffutils \
      ncurses-devel libuuid-devel zlib-devel lz4-devel openssl-libs \
    && dnf clean all

# Jolt from source (bootstrap seed is checked in -- no build step, clone and
# run). PINNED to a tag, not a floating clone of main, so `jolt image` is
# reproducible. Cloned before Chez, because the Chez build below applies the
# kernel patches this checkout carries.
RUN git clone --recurse-submodules --depth 1 --branch v${JOLT_VERSION} https://github.com/jolt-lang/jolt.git /opt/jolt
ENV PATH=/opt/jolt/bin:$PATH

# Chez Scheme from source: the distro-package route ships no kernel dev files
# (libkernel.a, scheme.h), which `joltc build` needs to link a binary.
RUN git clone --depth 1 --branch v${CHEZ_VERSION} https://github.com/cisco/ChezScheme.git /tmp/chez-src \
    && if [ "${CHEZ_PATCHES}" = "1" ] && [ -f /opt/jolt/ci/apply-chez-patches.sh ]; then \
         sh /opt/jolt/ci/apply-chez-patches.sh /tmp/chez-src; \
       else echo "building stock Chez (CHEZ_PATCHES=${CHEZ_PATCHES})"; fi \
    && cd /tmp/chez-src \
    && ./configure --installprefix=/opt/chez --threads --disable-x11 \
    && make -j"$(nproc)" \
    && make install \
    && printf '#!/bin/sh\nexec /opt/chez/bin/scheme "$@"\n' > /opt/chez/bin/chez \
    && chmod +x /opt/chez/bin/chez \
    && rm -rf /tmp/chez-src
ENV PATH=/opt/chez/bin:$PATH
# From v0.8.33 on, jolt never takes a Chez from PATH ("No Chez Scheme for
# jolt: run `make deps` ... or set JOLT_CHEZ"); it wants this one named.
# Older versions ignore the variable.
ENV JOLT_CHEZ=/opt/chez/bin/scheme

# joltc's build tooling shells out to `which` (locate chez) and `xxd` (embed
# the boot image; ships in vim-common) -- neither is in AL2023 by default.
# Separate layer (not in the main dnf install) to keep the Chez build cached.
RUN dnf install -y which vim-common && dnf clean all

# WORKDIR is /var/task, matching a deployed custom-runtime zip's own cwd on
# Lambda -- not an arbitrary build-only name.
WORKDIR /var/task
COPY deps.edn ./
COPY src ./src

# Flags for `joltc build`. --closed-world prunes every def -main can't reach
# and drops the compiler, --opt is jolt's release optimizer. Measured on this
# handler (jolt v0.8.33, macOS arm64) they take the binary from 26.6 MB to
# 13.0 MB and peak RSS from 132 MB to 77 MB. JOLT_BUILD_FLAGS="" builds the
# plain binary every release before this default produced.
# Declared here, not at the top: an ARG above a RUN is part of that RUN's
# cache key, so switching flags or variant would rebuild Chez.
ARG JOLT_BUILD_FLAGS="--closed-world --opt"
# runtime: the Runtime API loop on jolt-lang/http-client (net.b12n.lambda-mvp.main).
# web: the same handler served by plumeria behind the Lambda Web Adapter layer
# (net.b12n.lambda-mvp.web). See docs/guide/web-adapter.md.
ARG LAMBDA_VARIANT=runtime

# The Lambda entry point: a self-contained native executable named bootstrap.
RUN case "${LAMBDA_VARIANT}" in \
      runtime) main=net.b12n.lambda-mvp.main; alias="" ;; \
      web)     main=net.b12n.lambda-mvp.web; alias="-A:web" ;; \
      *) echo "LAMBDA_VARIANT must be runtime or web, got ${LAMBDA_VARIANT}" >&2; exit 1 ;; \
    esac \
    && joltc $alias build ${JOLT_BUILD_FLAGS} -m "$main" -o bootstrap

# What this build was made from, so `jolt bench` can print it above its table.
RUN printf '{:variant "%s" :jolt-version "%s" :chez-version "%s" :chez-patches "%s" :build-flags "%s" :bootstrap-bytes %s}\n' \
      "${LAMBDA_VARIANT}" "${JOLT_VERSION}" "${CHEZ_VERSION}" "${CHEZ_PATCHES}" "${JOLT_BUILD_FLAGS}" "$(stat -c %s bootstrap)" \
      > build-info.edn && cat build-info.edn

# Bundle every non-glibc shared library the binary links (ldd) or dlopens at
# startup (the http-client's :jolt/native list: libz, libssl, libcrypto) into
# lib/ -- Lambda's LD_LIBRARY_PATH includes /var/task/lib. glibc itself must
# come from the execution environment, never the zip.
RUN mkdir -p lib \
    && for f in $(ldd bootstrap | awk '/=> \// {print $3}' \
                  | grep -Ev 'libc\.so|libm\.so|libpthread|libdl|librt|ld-linux|libresolv|libnss'); do \
         cp -v "$f" lib/; done \
    && for name in libz.so.1 libssl.so.3 libcrypto.so.3; do \
         [ -e "lib/$name" ] || cp -v "/usr/lib64/$name" lib/; done \
    && zip -r lambda.zip bootstrap lib \
    && ldd bootstrap && ls -la lib/ \
    && ls -l lambda.zip

FROM scratch AS export
COPY --from=build /var/task/bootstrap /bootstrap
COPY --from=build /var/task/lambda.zip /lambda.zip
COPY --from=build /var/task/build-info.edn /build-info.edn
