import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Identity, Identity_JsonCodec, Identity_UEBACodec} from './Identity.js'
import {VersionInfo, VersionInfo_JsonCodec, VersionInfo_UEBACodec} from './VersionInfo.js'

export class LoginResult implements BaboonGeneratedLatest {
    private readonly _identity: Identity;
    private readonly _versions: VersionInfo;

    constructor(identity: Identity, versions: VersionInfo) {
        this._identity = identity
        this._versions = versions
    }

    public get identity(): Identity {
        return this._identity;
    }
    public get versions(): VersionInfo {
        return this._versions;
    }

    public toJSON(): Record<string, unknown> {
        return {
            identity: this._identity,
            versions: this._versions
        };
    }

    public with(overrides: {identity?: Identity; versions?: VersionInfo}): LoginResult {
        return new LoginResult(
            'identity' in overrides ? overrides.identity! : this._identity,
            'versions' in overrides ? overrides.versions! : this._versions
        );
    }

    public static fromPlain(obj: {identity: Identity; versions: VersionInfo}): LoginResult {
        return new LoginResult(
            obj.identity,
            obj.versions
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return LoginResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return LoginResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#LoginResult'
    public baboonTypeIdentifier() {
        return LoginResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return LoginResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return LoginResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return LoginResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): LoginResult_JsonCodec {
        return LoginResult_JsonCodec.instance
    }
    public static binCodec(): LoginResult_UEBACodec {
        return LoginResult_UEBACodec.instance
    }
}

export class LoginResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: LoginResult): unknown {
        if (this !== LoginResult_JsonCodec.lazyInstance.value) {
          return LoginResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "identity": Identity_JsonCodec.instance.encode(BaboonCodecContext.Default, value.identity),
            "versions": VersionInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.versions),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): LoginResult {
        if (this !== LoginResult_JsonCodec .lazyInstance.value) {
            return LoginResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new LoginResult (
            Identity_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["identity"]),
            VersionInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["versions"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return LoginResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return LoginResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#LoginResult'
    public baboonTypeIdentifier() {
        return LoginResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new LoginResult_JsonCodec())
    public static get instance(): LoginResult_JsonCodec {
        return LoginResult_JsonCodec.lazyInstance.value
    }
}

export class LoginResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: LoginResult, writer: BaboonBinWriter): void {
        if (this !== LoginResult_UEBACodec.lazyInstance.value) {
            LoginResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Identity_UEBACodec.instance.encode(ctx, value.identity, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                VersionInfo_UEBACodec.instance.encode(ctx, value.versions, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Identity_UEBACodec.instance.encode(ctx, value.identity, writer);
            VersionInfo_UEBACodec.instance.encode(ctx, value.versions, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): LoginResult {
        if (this !== LoginResult_UEBACodec .lazyInstance.value) {
            return LoginResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const identity = Identity_UEBACodec.instance.decode(ctx, reader);
        const versions = VersionInfo_UEBACodec.instance.decode(ctx, reader);
        return new LoginResult(
            identity,
            versions,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return LoginResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return LoginResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#LoginResult'
    public baboonTypeIdentifier() {
        return LoginResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new LoginResult_UEBACodec())
    public static get instance(): LoginResult_UEBACodec {
        return LoginResult_UEBACodec.lazyInstance.value
    }
}