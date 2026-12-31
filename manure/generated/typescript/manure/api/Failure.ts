import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ErrorCode, ErrorCode_JsonCodec, ErrorCode_UEBACodec} from './ErrorCode.js'

export class Failure implements BaboonGeneratedLatest {
    private readonly _code: ErrorCode;
    private readonly _message: string;
    private readonly _retryAfterSeconds: number | undefined;

    constructor(code: ErrorCode, message: string, retryAfterSeconds: number | undefined) {
        this._code = code
        this._message = message
        this._retryAfterSeconds = retryAfterSeconds
    }

    public get code(): ErrorCode {
        return this._code;
    }
    public get message(): string {
        return this._message;
    }
    public get retryAfterSeconds(): number | undefined {
        return this._retryAfterSeconds;
    }

    public toJSON(): Record<string, unknown> {
        return {
            code: this._code,
            message: this._message,
            retryAfterSeconds: this._retryAfterSeconds !== undefined ? this._retryAfterSeconds : undefined
        };
    }

    public with(overrides: {code?: ErrorCode; message?: string; retryAfterSeconds?: number | undefined}): Failure {
        return new Failure(
            'code' in overrides ? overrides.code! : this._code,
            'message' in overrides ? overrides.message! : this._message,
            'retryAfterSeconds' in overrides ? overrides.retryAfterSeconds! : this._retryAfterSeconds
        );
    }

    public static fromPlain(obj: {code: ErrorCode; message: string; retryAfterSeconds: number | undefined}): Failure {
        return new Failure(
            obj.code,
            obj.message,
            obj.retryAfterSeconds
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Failure.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Failure'
    public baboonTypeIdentifier() {
        return Failure.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Failure.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Failure.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Failure.BaboonMinReaderVersions
    }
    public static jsonCodec(): Failure_JsonCodec {
        return Failure_JsonCodec.instance
    }
    public static binCodec(): Failure_UEBACodec {
        return Failure_UEBACodec.instance
    }
}

export class Failure_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Failure): unknown {
        if (this !== Failure_JsonCodec.lazyInstance.value) {
          return Failure_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "code": ErrorCode_JsonCodec.instance.encode(BaboonCodecContext.Default, value.code),
            "message": value.message,
            "retryAfterSeconds": value.retryAfterSeconds === undefined ? null : value.retryAfterSeconds,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Failure {
        if (this !== Failure_JsonCodec .lazyInstance.value) {
            return Failure_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Failure (
            ErrorCode_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["code"]),
            obj["message"] as string,
            obj["retryAfterSeconds"] === undefined || obj["retryAfterSeconds"] === null ? undefined : obj["retryAfterSeconds"] === undefined || obj["retryAfterSeconds"] === null ? undefined : BaboonJsonDecode.i32(obj["retryAfterSeconds"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Failure_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Failure'
    public baboonTypeIdentifier() {
        return Failure_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Failure_JsonCodec())
    public static get instance(): Failure_JsonCodec {
        return Failure_JsonCodec.lazyInstance.value
    }
}

export class Failure_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Failure, writer: BaboonBinWriter): void {
        if (this !== Failure_UEBACodec.lazyInstance.value) {
            Failure_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                ErrorCode_UEBACodec.instance.encode(ctx, value.code, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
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
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.retryAfterSeconds === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.retryAfterSeconds);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ErrorCode_UEBACodec.instance.encode(ctx, value.code, writer);
            BinTools.writeString(writer, value.message);
            if (value.retryAfterSeconds === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.retryAfterSeconds);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Failure {
        if (this !== Failure_UEBACodec .lazyInstance.value) {
            return Failure_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const code = ErrorCode_UEBACodec.instance.decode(ctx, reader);
        const message = BinTools.readString(reader);
        const retryAfterSeconds = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        return new Failure(
            code,
            message,
            retryAfterSeconds,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Failure_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Failure'
    public baboonTypeIdentifier() {
        return Failure_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Failure_UEBACodec())
    public static get instance(): Failure_UEBACodec {
        return Failure_UEBACodec.lazyInstance.value
    }
}