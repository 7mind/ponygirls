import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class RecoverRequest implements BaboonGeneratedLatest {
    private readonly _username: string;
    private readonly _totp: string;
    private readonly _password: string;

    constructor(username: string, totp: string, password: string) {
        this._username = username
        this._totp = totp
        this._password = password
    }

    public get username(): string {
        return this._username;
    }
    public get totp(): string {
        return this._totp;
    }
    public get password(): string {
        return this._password;
    }

    public toJSON(): Record<string, unknown> {
        return {
            username: this._username,
            totp: this._totp,
            password: this._password
        };
    }

    public with(overrides: {username?: string; totp?: string; password?: string}): RecoverRequest {
        return new RecoverRequest(
            'username' in overrides ? overrides.username! : this._username,
            'totp' in overrides ? overrides.totp! : this._totp,
            'password' in overrides ? overrides.password! : this._password
        );
    }

    public static fromPlain(obj: {username: string; totp: string; password: string}): RecoverRequest {
        return new RecoverRequest(
            obj.username,
            obj.totp,
            obj.password
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RecoverRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return RecoverRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#RecoverRequest'
    public baboonTypeIdentifier() {
        return RecoverRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return RecoverRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return RecoverRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return RecoverRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): RecoverRequest_JsonCodec {
        return RecoverRequest_JsonCodec.instance
    }
    public static binCodec(): RecoverRequest_UEBACodec {
        return RecoverRequest_UEBACodec.instance
    }
}

export class RecoverRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RecoverRequest): unknown {
        if (this !== RecoverRequest_JsonCodec.lazyInstance.value) {
          return RecoverRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "username": value.username,
            "totp": value.totp,
            "password": value.password,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RecoverRequest {
        if (this !== RecoverRequest_JsonCodec .lazyInstance.value) {
            return RecoverRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RecoverRequest (
            obj["username"] as string,
            obj["totp"] as string,
            obj["password"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RecoverRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return RecoverRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#RecoverRequest'
    public baboonTypeIdentifier() {
        return RecoverRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RecoverRequest_JsonCodec())
    public static get instance(): RecoverRequest_JsonCodec {
        return RecoverRequest_JsonCodec.lazyInstance.value
    }
}

export class RecoverRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RecoverRequest, writer: BaboonBinWriter): void {
        if (this !== RecoverRequest_UEBACodec.lazyInstance.value) {
            RecoverRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.username);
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
                BinTools.writeString(buffer, value.totp);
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
                BinTools.writeString(buffer, value.password);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.username);
            BinTools.writeString(writer, value.totp);
            BinTools.writeString(writer, value.password);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RecoverRequest {
        if (this !== RecoverRequest_UEBACodec .lazyInstance.value) {
            return RecoverRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const username = BinTools.readString(reader);
        const totp = BinTools.readString(reader);
        const password = BinTools.readString(reader);
        return new RecoverRequest(
            username,
            totp,
            password,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RecoverRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return RecoverRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#RecoverRequest'
    public baboonTypeIdentifier() {
        return RecoverRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RecoverRequest_UEBACodec())
    public static get instance(): RecoverRequest_UEBACodec {
        return RecoverRequest_UEBACodec.lazyInstance.value
    }
}