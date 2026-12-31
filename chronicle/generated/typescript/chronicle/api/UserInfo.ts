import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Scope, Scope_JsonCodec, Scope_UEBACodec} from './Scope.js'

export class UserInfo implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _login: string;
    private readonly _scopes: Array<Scope>;

    constructor(id: string, login: string, scopes: Array<Scope>) {
        this._id = id
        this._login = login
        this._scopes = scopes
    }

    public get id(): string {
        return this._id;
    }
    public get login(): string {
        return this._login;
    }
    public get scopes(): Array<Scope> {
        return this._scopes;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            login: this._login,
            scopes: this._scopes
        };
    }

    public with(overrides: {id?: string; login?: string; scopes?: Array<Scope>}): UserInfo {
        return new UserInfo(
            'id' in overrides ? overrides.id! : this._id,
            'login' in overrides ? overrides.login! : this._login,
            'scopes' in overrides ? overrides.scopes! : this._scopes
        );
    }

    public static fromPlain(obj: {id: string; login: string; scopes: Array<Scope>}): UserInfo {
        return new UserInfo(
            obj.id,
            obj.login,
            obj.scopes
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UserInfo.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UserInfo.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UserInfo'
    public baboonTypeIdentifier() {
        return UserInfo.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return UserInfo.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return UserInfo.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return UserInfo.BaboonMinReaderVersions
    }
    public static jsonCodec(): UserInfo_JsonCodec {
        return UserInfo_JsonCodec.instance
    }
    public static binCodec(): UserInfo_UEBACodec {
        return UserInfo_UEBACodec.instance
    }
}

export class UserInfo_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: UserInfo): unknown {
        if (this !== UserInfo_JsonCodec.lazyInstance.value) {
          return UserInfo_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "login": value.login,
            "scopes": Array.from(value.scopes).map(item => Scope_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): UserInfo {
        if (this !== UserInfo_JsonCodec .lazyInstance.value) {
            return UserInfo_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new UserInfo (
            obj["id"] as string,
            obj["login"] as string,
            (obj["scopes"] as unknown[]).map(item => Scope_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UserInfo_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UserInfo_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UserInfo'
    public baboonTypeIdentifier() {
        return UserInfo_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new UserInfo_JsonCodec())
    public static get instance(): UserInfo_JsonCodec {
        return UserInfo_JsonCodec.lazyInstance.value
    }
}

export class UserInfo_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: UserInfo, writer: BaboonBinWriter): void {
        if (this !== UserInfo_UEBACodec.lazyInstance.value) {
            UserInfo_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.id);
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
                BinTools.writeString(buffer, value.login);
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
                BinTools.writeI32(buffer, Array.from(value.scopes).length);
            for (const item of value.scopes) {
                Scope_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.id);
            BinTools.writeString(writer, value.login);
            BinTools.writeI32(writer, Array.from(value.scopes).length);
            for (const item of value.scopes) {
                Scope_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): UserInfo {
        if (this !== UserInfo_UEBACodec .lazyInstance.value) {
            return UserInfo_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readString(reader);
        const login = BinTools.readString(reader);
        const scopes = Array.from({ length: BinTools.readCount(reader) }, () => Scope_UEBACodec.instance.decode(ctx, reader));
        return new UserInfo(
            id,
            login,
            scopes,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UserInfo_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UserInfo_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UserInfo'
    public baboonTypeIdentifier() {
        return UserInfo_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new UserInfo_UEBACodec())
    public static get instance(): UserInfo_UEBACodec {
        return UserInfo_UEBACodec.lazyInstance.value
    }
}