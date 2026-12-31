import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Operation, Operation_JsonCodec, Operation_UEBACodec} from './Operation.js'

export class CurationProposal implements BaboonGeneratedLatest {
    private readonly _expectedGeneration: bigint;
    private readonly _frontier: bigint;
    private readonly _operations: Array<Operation>;

    constructor(expectedGeneration: bigint, frontier: bigint, operations: Array<Operation>) {
        this._expectedGeneration = expectedGeneration
        this._frontier = frontier
        this._operations = operations
    }

    public get expectedGeneration(): bigint {
        return this._expectedGeneration;
    }
    public get frontier(): bigint {
        return this._frontier;
    }
    public get operations(): Array<Operation> {
        return this._operations;
    }

    public toJSON(): Record<string, unknown> {
        return {
            expectedGeneration: this._expectedGeneration,
            frontier: this._frontier,
            operations: this._operations
        };
    }

    public with(overrides: {expectedGeneration?: bigint; frontier?: bigint; operations?: Array<Operation>}): CurationProposal {
        return new CurationProposal(
            'expectedGeneration' in overrides ? overrides.expectedGeneration! : this._expectedGeneration,
            'frontier' in overrides ? overrides.frontier! : this._frontier,
            'operations' in overrides ? overrides.operations! : this._operations
        );
    }

    public static fromPlain(obj: {expectedGeneration: bigint; frontier: bigint; operations: Array<Operation>}): CurationProposal {
        return new CurationProposal(
            obj.expectedGeneration,
            obj.frontier,
            obj.operations
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationProposal.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationProposal.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationProposal'
    public baboonTypeIdentifier() {
        return CurationProposal.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return CurationProposal.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return CurationProposal.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return CurationProposal.BaboonMinReaderVersions
    }
    public static jsonCodec(): CurationProposal_JsonCodec {
        return CurationProposal_JsonCodec.instance
    }
    public static binCodec(): CurationProposal_UEBACodec {
        return CurationProposal_UEBACodec.instance
    }
}

export class CurationProposal_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CurationProposal): unknown {
        if (this !== CurationProposal_JsonCodec.lazyInstance.value) {
          return CurationProposal_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "expectedGeneration": value.expectedGeneration.toString(),
            "frontier": value.frontier.toString(),
            "operations": Array.from(value.operations).map(item => Operation_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CurationProposal {
        if (this !== CurationProposal_JsonCodec .lazyInstance.value) {
            return CurationProposal_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CurationProposal (
            BaboonJsonDecode.i64(obj["expectedGeneration"]),
            BaboonJsonDecode.i64(obj["frontier"]),
            (obj["operations"] as unknown[]).map(item => Operation_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationProposal_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationProposal_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationProposal'
    public baboonTypeIdentifier() {
        return CurationProposal_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationProposal_JsonCodec())
    public static get instance(): CurationProposal_JsonCodec {
        return CurationProposal_JsonCodec.lazyInstance.value
    }
}

export class CurationProposal_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CurationProposal, writer: BaboonBinWriter): void {
        if (this !== CurationProposal_UEBACodec.lazyInstance.value) {
            CurationProposal_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.expectedGeneration);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.frontier);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.operations).length);
            for (const item of value.operations) {
                Operation_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeI64(writer, value.expectedGeneration);
            BinTools.writeI64(writer, value.frontier);
            BinTools.writeI32(writer, Array.from(value.operations).length);
            for (const item of value.operations) {
                Operation_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CurationProposal {
        if (this !== CurationProposal_UEBACodec .lazyInstance.value) {
            return CurationProposal_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const expectedGeneration = BinTools.readI64(reader);
        const frontier = BinTools.readI64(reader);
        const operations = Array.from({ length: BinTools.readCount(reader) }, () => Operation_UEBACodec.instance.decode(ctx, reader));
        return new CurationProposal(
            expectedGeneration,
            frontier,
            operations,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationProposal_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationProposal_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationProposal'
    public baboonTypeIdentifier() {
        return CurationProposal_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationProposal_UEBACodec())
    public static get instance(): CurationProposal_UEBACodec {
        return CurationProposal_UEBACodec.lazyInstance.value
    }
}