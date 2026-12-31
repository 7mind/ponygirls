import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Operation, Operation_JsonCodec, Operation_UEBACodec} from './Operation.js'

export class ArchiveHelpOffer implements BaboonGeneratedLatest {
    private readonly _requestId: string;
    private readonly _operation: Operation;
    private readonly _wantArchiveReader: boolean;

    constructor(requestId: string, operation: Operation, wantArchiveReader: boolean) {
        this._requestId = requestId
        this._operation = operation
        this._wantArchiveReader = wantArchiveReader
    }

    public get requestId(): string {
        return this._requestId;
    }
    public get operation(): Operation {
        return this._operation;
    }
    public get wantArchiveReader(): boolean {
        return this._wantArchiveReader;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requestId: this._requestId,
            operation: this._operation,
            wantArchiveReader: this._wantArchiveReader
        };
    }

    public with(overrides: {requestId?: string; operation?: Operation; wantArchiveReader?: boolean}): ArchiveHelpOffer {
        return new ArchiveHelpOffer(
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'operation' in overrides ? overrides.operation! : this._operation,
            'wantArchiveReader' in overrides ? overrides.wantArchiveReader! : this._wantArchiveReader
        );
    }

    public static fromPlain(obj: {requestId: string; operation: Operation; wantArchiveReader: boolean}): ArchiveHelpOffer {
        return new ArchiveHelpOffer(
            obj.requestId,
            obj.operation,
            obj.wantArchiveReader
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveHelpOffer.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveHelpOffer.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveHelpOffer'
    public baboonTypeIdentifier() {
        return ArchiveHelpOffer.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ArchiveHelpOffer.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ArchiveHelpOffer.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ArchiveHelpOffer.BaboonMinReaderVersions
    }
    public static jsonCodec(): ArchiveHelpOffer_JsonCodec {
        return ArchiveHelpOffer_JsonCodec.instance
    }
    public static binCodec(): ArchiveHelpOffer_UEBACodec {
        return ArchiveHelpOffer_UEBACodec.instance
    }
}

export class ArchiveHelpOffer_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveHelpOffer): unknown {
        if (this !== ArchiveHelpOffer_JsonCodec.lazyInstance.value) {
          return ArchiveHelpOffer_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requestId": value.requestId,
            "operation": Operation_JsonCodec.instance.encode(BaboonCodecContext.Default, value.operation),
            "wantArchiveReader": value.wantArchiveReader,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ArchiveHelpOffer {
        if (this !== ArchiveHelpOffer_JsonCodec .lazyInstance.value) {
            return ArchiveHelpOffer_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ArchiveHelpOffer (
            obj["requestId"] as string,
            Operation_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["operation"]),
            obj["wantArchiveReader"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveHelpOffer_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveHelpOffer_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveHelpOffer'
    public baboonTypeIdentifier() {
        return ArchiveHelpOffer_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveHelpOffer_JsonCodec())
    public static get instance(): ArchiveHelpOffer_JsonCodec {
        return ArchiveHelpOffer_JsonCodec.lazyInstance.value
    }
}

export class ArchiveHelpOffer_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveHelpOffer, writer: BaboonBinWriter): void {
        if (this !== ArchiveHelpOffer_UEBACodec.lazyInstance.value) {
            ArchiveHelpOffer_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.requestId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Operation_UEBACodec.instance.encode(ctx, value.operation, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.wantArchiveReader);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.requestId);
            Operation_UEBACodec.instance.encode(ctx, value.operation, writer);
            BinTools.writeBool(writer, value.wantArchiveReader);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ArchiveHelpOffer {
        if (this !== ArchiveHelpOffer_UEBACodec .lazyInstance.value) {
            return ArchiveHelpOffer_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        const operation = Operation_UEBACodec.instance.decode(ctx, reader);
        const wantArchiveReader = BinTools.readBool(reader);
        return new ArchiveHelpOffer(
            requestId,
            operation,
            wantArchiveReader,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveHelpOffer_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveHelpOffer_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveHelpOffer'
    public baboonTypeIdentifier() {
        return ArchiveHelpOffer_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveHelpOffer_UEBACodec())
    public static get instance(): ArchiveHelpOffer_UEBACodec {
        return ArchiveHelpOffer_UEBACodec.lazyInstance.value
    }
}