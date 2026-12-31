import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class InspectEnrollmentRequest implements BaboonGeneratedLatest {
    private readonly _code: string;

    constructor(code: string) {
        this._code = code
    }

    public get code(): string {
        return this._code;
    }

    public toJSON(): Record<string, unknown> {
        return {
            code: this._code
        };
    }

    public with(overrides: {code?: string}): InspectEnrollmentRequest {
        return new InspectEnrollmentRequest(
            'code' in overrides ? overrides.code! : this._code
        );
    }

    public static fromPlain(obj: {code: string}): InspectEnrollmentRequest {
        return new InspectEnrollmentRequest(
            obj.code
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return InspectEnrollmentRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return InspectEnrollmentRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#InspectEnrollmentRequest'
    public baboonTypeIdentifier() {
        return InspectEnrollmentRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return InspectEnrollmentRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return InspectEnrollmentRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return InspectEnrollmentRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): InspectEnrollmentRequest_JsonCodec {
        return InspectEnrollmentRequest_JsonCodec.instance
    }
    public static binCodec(): InspectEnrollmentRequest_UEBACodec {
        return InspectEnrollmentRequest_UEBACodec.instance
    }
}

export class InspectEnrollmentRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: InspectEnrollmentRequest): unknown {
        if (this !== InspectEnrollmentRequest_JsonCodec.lazyInstance.value) {
          return InspectEnrollmentRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "code": value.code,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): InspectEnrollmentRequest {
        if (this !== InspectEnrollmentRequest_JsonCodec .lazyInstance.value) {
            return InspectEnrollmentRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new InspectEnrollmentRequest (
            obj["code"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return InspectEnrollmentRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return InspectEnrollmentRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#InspectEnrollmentRequest'
    public baboonTypeIdentifier() {
        return InspectEnrollmentRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new InspectEnrollmentRequest_JsonCodec())
    public static get instance(): InspectEnrollmentRequest_JsonCodec {
        return InspectEnrollmentRequest_JsonCodec.lazyInstance.value
    }
}

export class InspectEnrollmentRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: InspectEnrollmentRequest, writer: BaboonBinWriter): void {
        if (this !== InspectEnrollmentRequest_UEBACodec.lazyInstance.value) {
            InspectEnrollmentRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.code);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): InspectEnrollmentRequest {
        if (this !== InspectEnrollmentRequest_UEBACodec .lazyInstance.value) {
            return InspectEnrollmentRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const code = BinTools.readString(reader);
        return new InspectEnrollmentRequest(
            code,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return InspectEnrollmentRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return InspectEnrollmentRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#InspectEnrollmentRequest'
    public baboonTypeIdentifier() {
        return InspectEnrollmentRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new InspectEnrollmentRequest_UEBACodec())
    public static get instance(): InspectEnrollmentRequest_UEBACodec {
        return InspectEnrollmentRequest_UEBACodec.lazyInstance.value
    }
}