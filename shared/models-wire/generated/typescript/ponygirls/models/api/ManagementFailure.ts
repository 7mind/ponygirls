import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class ManagementFailure implements BaboonGeneratedLatest {
    private readonly _code: string;
    private readonly _message: string;
    private readonly _retryAfterSeconds: number | undefined;

    constructor(code: string, message: string, retryAfterSeconds: number | undefined) {
        this._code = code
        this._message = message
        this._retryAfterSeconds = retryAfterSeconds
    }

    public get code(): string {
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

    public with(overrides: {code?: string; message?: string; retryAfterSeconds?: number | undefined}): ManagementFailure {
        return new ManagementFailure(
            'code' in overrides ? overrides.code! : this._code,
            'message' in overrides ? overrides.message! : this._message,
            'retryAfterSeconds' in overrides ? overrides.retryAfterSeconds! : this._retryAfterSeconds
        );
    }

    public static fromPlain(obj: {code: string; message: string; retryAfterSeconds: number | undefined}): ManagementFailure {
        return new ManagementFailure(
            obj.code,
            obj.message,
            obj.retryAfterSeconds
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManagementFailure.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return ManagementFailure.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#ManagementFailure'
    public baboonTypeIdentifier() {
        return ManagementFailure.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ManagementFailure.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ManagementFailure.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ManagementFailure.BaboonMinReaderVersions
    }
    public static jsonCodec(): ManagementFailure_JsonCodec {
        return ManagementFailure_JsonCodec.instance
    }
    public static binCodec(): ManagementFailure_UEBACodec {
        return ManagementFailure_UEBACodec.instance
    }
}

export class ManagementFailure_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ManagementFailure): unknown {
        if (this !== ManagementFailure_JsonCodec.lazyInstance.value) {
          return ManagementFailure_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "code": value.code,
            "message": value.message,
            "retryAfterSeconds": value.retryAfterSeconds === undefined ? null : value.retryAfterSeconds,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ManagementFailure {
        if (this !== ManagementFailure_JsonCodec .lazyInstance.value) {
            return ManagementFailure_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ManagementFailure (
            obj["code"] as string,
            obj["message"] as string,
            obj["retryAfterSeconds"] === undefined || obj["retryAfterSeconds"] === null ? undefined : obj["retryAfterSeconds"] === undefined || obj["retryAfterSeconds"] === null ? undefined : BaboonJsonDecode.i32(obj["retryAfterSeconds"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManagementFailure_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return ManagementFailure_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#ManagementFailure'
    public baboonTypeIdentifier() {
        return ManagementFailure_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ManagementFailure_JsonCodec())
    public static get instance(): ManagementFailure_JsonCodec {
        return ManagementFailure_JsonCodec.lazyInstance.value
    }
}

export class ManagementFailure_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ManagementFailure, writer: BaboonBinWriter): void {
        if (this !== ManagementFailure_UEBACodec.lazyInstance.value) {
            ManagementFailure_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
            BinTools.writeString(writer, value.code);
            BinTools.writeString(writer, value.message);
            if (value.retryAfterSeconds === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.retryAfterSeconds);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ManagementFailure {
        if (this !== ManagementFailure_UEBACodec .lazyInstance.value) {
            return ManagementFailure_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const code = BinTools.readString(reader);
        const message = BinTools.readString(reader);
        const retryAfterSeconds = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        return new ManagementFailure(
            code,
            message,
            retryAfterSeconds,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManagementFailure_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return ManagementFailure_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#ManagementFailure'
    public baboonTypeIdentifier() {
        return ManagementFailure_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ManagementFailure_UEBACodec())
    public static get instance(): ManagementFailure_UEBACodec {
        return ManagementFailure_UEBACodec.lazyInstance.value
    }
}