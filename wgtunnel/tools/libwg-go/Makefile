# SPDX-License-Identifier: Apache-2.0
#
# Copyright © 2017-2023 WireGuard LLC. All Rights Reserved.

BUILDDIR ?= $(CURDIR)/build
DESTDIR ?= $(CURDIR)/out

NDK_GO_ARCH_MAP_x86 := 386
NDK_GO_ARCH_MAP_x86_64 := amd64
NDK_GO_ARCH_MAP_arm := arm
NDK_GO_ARCH_MAP_arm64 := arm64
NDK_GO_ARCH_MAP_mips := mipsx
NDK_GO_ARCH_MAP_mips64 := mips64x
CD_TAG := 1.5.9
CD_COMMIT := df5104dff15574f71dc08642343846d0c89ea41f
comma := ,
CLANG_FLAGS := --target=$(TARGET) --sysroot=$(SYSROOT)
export CGO_CFLAGS := $(CLANG_FLAGS) $(subst -mthumb,-marm,$(CFLAGS))
export CGO_LDFLAGS := $(CLANG_FLAGS) $(patsubst -Wl$(comma)--build-id=%,-Wl$(comma)--build-id=none,$(LDFLAGS)) -Wl,-soname=libwg-go.so
export GOARCH := $(NDK_GO_ARCH_MAP_$(ANDROID_ARCH_NAME))
export GOOS := android
export CGO_ENABLED := 1

# Must match the `go` directive in go.mod. If it is lower, cmd/go silently
# switches to an unpatched toolchain from the proxy and the boottime patch below
# stops reaching the binary; GOTOOLCHAIN=local makes that a build error instead.
GO_VERSION := 1.26.10
GO_PLATFORM := $(shell uname -s | tr '[:upper:]' '[:lower:]')-$(NDK_GO_ARCH_MAP_$(shell uname -m))
GO_TARBALL := go$(GO_VERSION).$(GO_PLATFORM).tar.gz
GO_HASH_darwin-amd64 := e820ab780c273ae4a340b79d0f3c4313b74ee029aa3874792145d44b9f4f91da
GO_HASH_darwin-arm64 := 0b5183492292ada170f9b561a834863808dd02edba599e4ad0e89899330020b3
GO_HASH_linux-amd64 := ccfe7ae822d2c2f41f4fe7c956199967a4dac22d0ee0d2b2bfdb440aab3b20c5
export GOTOOLCHAIN := local

default: $(DESTDIR)/libwg-go.so

$(GRADLE_USER_HOME)/caches/golang/$(GO_TARBALL):
	mkdir -p "$(dir $@)"
	flock "$@.lock" -c ' \
	[ -f "$@" ] && exit 0; \
	curl -o "$@.tmp" "https://dl.google.com/go/$(GO_TARBALL)" || exit 1; \
	sum=$$(sha256sum "$@.tmp" | cut -d" " -f1); \
	[ "$$sum" = "$(GO_HASH_$(GO_PLATFORM))" ] || \
	  { echo "$(GO_TARBALL): checksum mismatch ($$sum)" >&2; exit 1; }; \
	mv "$@.tmp" "$@"'

GO_PATCHES := goruntime-boottime-over-monotonic.diff goruntime-android-time32-syscalls.diff

# Re-extracts when a patch is newer than the marker, so editing one does not
# leave an already-prepared tree carrying the old runtime.
$(BUILDDIR)/go-$(GO_VERSION)/.prepared: $(GRADLE_USER_HOME)/caches/golang/$(GO_TARBALL) $(GO_PATCHES)
	mkdir -p "$(dir $@)"
	flock "$@.lock" -c ' \
	[ -f "$@" ] && [ -z "$$(find $(GO_PATCHES) -newer "$@")" ] && exit 0; \
	tar -C "$(dir $@)" --strip-components=1 -xzf "$<" && \
	for p in $(GO_PATCHES); do \
	  patch -p1 -f -N -r- -d "$(dir $@)" < "$$p" || exit 1; \
	done && \
	touch "$@"'
# -w drops DWARF. -s is omitted deliberately: it also drops the ELF symbol table,
# without which a crash here is an unresolvable address and the SYMBOL_TABLE
# upload in mobile/ and tv/ has nothing to extract. The packaged .so is stripped
# by AGP anyway.
LD_FLAGS := -w \
  -X github.com/Control-D-Inc/ctrld/cmd/cli.version=$(CD_TAG) \
  -X github.com/Control-D-Inc/ctrld/cmd/cli.commit=$(CD_COMMIT) \
  -X golang.zx2c4.com/wireguard/ipc.socketDirectory=/data/data/$(ANDROID_PACKAGE_NAME)/cache/wireguard \
  -buildid=
# Set PATH for build
$(DESTDIR)/libwg-go.so: export PATH := $(BUILDDIR)/go-$(GO_VERSION)/bin/:$(PATH)
# Build rule
# Sources listed so a source-only edit does not leave the old library in place.
$(DESTDIR)/libwg-go.so: $(BUILDDIR)/go-$(GO_VERSION)/.prepared go.mod go.sum $(wildcard *.go) $(wildcard *.c)
	go build -tags linux -ldflags='$(LD_FLAGS)' -v -trimpath -buildvcs=false -o "$@" -buildmode c-shared

.DELETE_ON_ERROR:
