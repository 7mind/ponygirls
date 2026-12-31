import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class AccountError implements BaboonGeneratedLatest {
    private readonly _code: string;
    private readonly _message: string;

    constructor(code: string, message: string) {
        this._code = code
        this._message = message
    }

    public get code(): string {
        return this._code;
    }
    public get message(): string {
        return this._message;
    }

    public toJSON(): Record<string, unknown> {
        return {
            code: this._code,
            message: this._message
        };
    }

    public with(overrides: {code?: string; message?: string}): AccountError {
        return new AccountError(
            'code' in overrides ? overrides.code! : this._code,
            'message' in overrides ? overrides.message! : this._message
        );
    }

    public static fromPlain(obj: {code: string; message: string}): AccountError {
        return new AccountError(
            obj.code,
            obj.message
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return AccountError.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return AccountError.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#AccountError'
    public baboonTypeIdentifier() {
        return AccountError.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return AccountError.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return AccountError.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return AccountError.BaboonMinReaderVersions
    }
    public static jsonCodec(): AccountError_JsonCodec {
        return AccountError_JsonCodec.instance
    }
    public static binCodec(): AccountError_UEBACodec {
        return AccountError_UEBACodec.instance
    }
}

export class AccountError_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: AccountError): unknown {
        if (this !== AccountError_JsonCodec.lazyInstance.value) {
          return AccountError_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "code": value.code,
            "message": value.message,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): AccountError {
        if (this !== AccountError_JsonCodec .lazyInstance.value) {
            return AccountError_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new AccountError (
            obj["code"] as string,
            obj["message"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return AccountError_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return AccountError_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#AccountError'
    public baboonTypeIdentifier() {
        return AccountError_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AccountError_JsonCodec())
    public static get instance(): AccountError_JsonCodec {
        return AccountError_JsonCodec.lazyInstance.value
    }
}

export class AccountError_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: AccountError, writer: BaboonBinWriter): void {
        if (this !== AccountError_UEBACodec.lazyInstance.value) {
            AccountError_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.code);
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
                BinTools.writeString(buffer, value.message);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.code);
            BinTools.writeString(writer, value.message);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): AccountError {
        if (this !== AccountError_UEBACodec .lazyInstance.value) {
            return AccountError_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const code = BinTools.readString(reader);
        const message = BinTools.readString(reader);
        return new AccountError(
            code,
            message,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return AccountError_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return AccountError_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#AccountError'
    public baboonTypeIdentifier() {
        return AccountError_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AccountError_UEBACodec())
    public static get instance(): AccountError_UEBACodec {
        return AccountError_UEBACodec.lazyInstance.value
    }
}