import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {UserInfo, UserInfo_JsonCodec, UserInfo_UEBACodec} from './UserInfo.js'
import {VersionInfo, VersionInfo_JsonCodec, VersionInfo_UEBACodec} from './VersionInfo.js'

export class LoginResponse implements BaboonGeneratedLatest {
    private readonly _user: UserInfo;
    private readonly _versions: VersionInfo;

    constructor(user: UserInfo, versions: VersionInfo) {
        this._user = user
        this._versions = versions
    }

    public get user(): UserInfo {
        return this._user;
    }
    public get versions(): VersionInfo {
        return this._versions;
    }

    public toJSON(): Record<string, unknown> {
        return {
            user: this._user,
            versions: this._versions
        };
    }

    public with(overrides: {user?: UserInfo; versions?: VersionInfo}): LoginResponse {
        return new LoginResponse(
            'user' in overrides ? overrides.user! : this._user,
            'versions' in overrides ? overrides.versions! : this._versions
        );
    }

    public static fromPlain(obj: {user: UserInfo; versions: VersionInfo}): LoginResponse {
        return new LoginResponse(
            obj.user,
            obj.versions
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return LoginResponse.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return LoginResponse.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#LoginResponse'
    public baboonTypeIdentifier() {
        return LoginResponse.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return LoginResponse.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return LoginResponse.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return LoginResponse.BaboonMinReaderVersions
    }
    public static jsonCodec(): LoginResponse_JsonCodec {
        return LoginResponse_JsonCodec.instance
    }
    public static binCodec(): LoginResponse_UEBACodec {
        return LoginResponse_UEBACodec.instance
    }
}

export class LoginResponse_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: LoginResponse): unknown {
        if (this !== LoginResponse_JsonCodec.lazyInstance.value) {
          return LoginResponse_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "user": UserInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.user),
            "versions": VersionInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.versions),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): LoginResponse {
        if (this !== LoginResponse_JsonCodec .lazyInstance.value) {
            return LoginResponse_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new LoginResponse (
            UserInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["user"]),
            VersionInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["versions"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return LoginResponse_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return LoginResponse_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#LoginResponse'
    public baboonTypeIdentifier() {
        return LoginResponse_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new LoginResponse_JsonCodec())
    public static get instance(): LoginResponse_JsonCodec {
        return LoginResponse_JsonCodec.lazyInstance.value
    }
}

export class LoginResponse_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: LoginResponse, writer: BaboonBinWriter): void {
        if (this !== LoginResponse_UEBACodec.lazyInstance.value) {
            LoginResponse_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                UserInfo_UEBACodec.instance.encode(ctx, value.user, buffer);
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
            UserInfo_UEBACodec.instance.encode(ctx, value.user, writer);
            VersionInfo_UEBACodec.instance.encode(ctx, value.versions, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): LoginResponse {
        if (this !== LoginResponse_UEBACodec .lazyInstance.value) {
            return LoginResponse_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const user = UserInfo_UEBACodec.instance.decode(ctx, reader);
        const versions = VersionInfo_UEBACodec.instance.decode(ctx, reader);
        return new LoginResponse(
            user,
            versions,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return LoginResponse_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return LoginResponse_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#LoginResponse'
    public baboonTypeIdentifier() {
        return LoginResponse_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new LoginResponse_UEBACodec())
    public static get instance(): LoginResponse_UEBACodec {
        return LoginResponse_UEBACodec.lazyInstance.value
    }
}