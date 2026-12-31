import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class SetIndexingRequest implements BaboonGeneratedLatest {
    private readonly _choice: string;

    constructor(choice: string) {
        this._choice = choice
    }

    public get choice(): string {
        return this._choice;
    }

    public toJSON(): Record<string, unknown> {
        return {
            choice: this._choice
        };
    }

    public with(overrides: {choice?: string}): SetIndexingRequest {
        return new SetIndexingRequest(
            'choice' in overrides ? overrides.choice! : this._choice
        );
    }

    public static fromPlain(obj: {choice: string}): SetIndexingRequest {
        return new SetIndexingRequest(
            obj.choice
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SetIndexingRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SetIndexingRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SetIndexingRequest'
    public baboonTypeIdentifier() {
        return SetIndexingRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SetIndexingRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SetIndexingRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SetIndexingRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): SetIndexingRequest_JsonCodec {
        return SetIndexingRequest_JsonCodec.instance
    }
    public static binCodec(): SetIndexingRequest_UEBACodec {
        return SetIndexingRequest_UEBACodec.instance
    }
}

export class SetIndexingRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SetIndexingRequest): unknown {
        if (this !== SetIndexingRequest_JsonCodec.lazyInstance.value) {
          return SetIndexingRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "choice": value.choice,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SetIndexingRequest {
        if (this !== SetIndexingRequest_JsonCodec .lazyInstance.value) {
            return SetIndexingRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SetIndexingRequest (
            obj["choice"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SetIndexingRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SetIndexingRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SetIndexingRequest'
    public baboonTypeIdentifier() {
        return SetIndexingRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SetIndexingRequest_JsonCodec())
    public static get instance(): SetIndexingRequest_JsonCodec {
        return SetIndexingRequest_JsonCodec.lazyInstance.value
    }
}

export class SetIndexingRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SetIndexingRequest, writer: BaboonBinWriter): void {
        if (this !== SetIndexingRequest_UEBACodec.lazyInstance.value) {
            SetIndexingRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.choice);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.choice);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SetIndexingRequest {
        if (this !== SetIndexingRequest_UEBACodec .lazyInstance.value) {
            return SetIndexingRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const choice = BinTools.readString(reader);
        return new SetIndexingRequest(
            choice,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SetIndexingRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SetIndexingRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SetIndexingRequest'
    public baboonTypeIdentifier() {
        return SetIndexingRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SetIndexingRequest_UEBACodec())
    public static get instance(): SetIndexingRequest_UEBACodec {
        return SetIndexingRequest_UEBACodec.lazyInstance.value
    }
}