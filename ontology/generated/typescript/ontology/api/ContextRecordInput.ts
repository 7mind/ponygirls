import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {OriginContextInput, OriginContextInput_JsonCodec, OriginContextInput_UEBACodec} from './OriginContextInput.js'
import {ReportedInheritance, ReportedInheritance_JsonCodec, ReportedInheritance_UEBACodec} from './ReportedInheritance.js'

export class ContextRecordInput implements BaboonGeneratedLatest {
    private readonly _origin: OriginContextInput;
    private readonly _reportedInherited: Array<ReportedInheritance>;

    constructor(origin: OriginContextInput, reportedInherited: Array<ReportedInheritance>) {
        this._origin = origin
        this._reportedInherited = reportedInherited
    }

    public get origin(): OriginContextInput {
        return this._origin;
    }
    public get reportedInherited(): Array<ReportedInheritance> {
        return this._reportedInherited;
    }

    public toJSON(): Record<string, unknown> {
        return {
            origin: this._origin,
            reportedInherited: this._reportedInherited
        };
    }

    public with(overrides: {origin?: OriginContextInput; reportedInherited?: Array<ReportedInheritance>}): ContextRecordInput {
        return new ContextRecordInput(
            'origin' in overrides ? overrides.origin! : this._origin,
            'reportedInherited' in overrides ? overrides.reportedInherited! : this._reportedInherited
        );
    }

    public static fromPlain(obj: {origin: OriginContextInput; reportedInherited: Array<ReportedInheritance>}): ContextRecordInput {
        return new ContextRecordInput(
            obj.origin,
            obj.reportedInherited
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ContextRecordInput.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ContextRecordInput.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ContextRecordInput'
    public baboonTypeIdentifier() {
        return ContextRecordInput.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ContextRecordInput.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ContextRecordInput.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ContextRecordInput.BaboonMinReaderVersions
    }
    public static jsonCodec(): ContextRecordInput_JsonCodec {
        return ContextRecordInput_JsonCodec.instance
    }
    public static binCodec(): ContextRecordInput_UEBACodec {
        return ContextRecordInput_UEBACodec.instance
    }
}

export class ContextRecordInput_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ContextRecordInput): unknown {
        if (this !== ContextRecordInput_JsonCodec.lazyInstance.value) {
          return ContextRecordInput_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "origin": OriginContextInput_JsonCodec.instance.encode(BaboonCodecContext.Default, value.origin),
            "reportedInherited": Array.from(value.reportedInherited).map(item => ReportedInheritance_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ContextRecordInput {
        if (this !== ContextRecordInput_JsonCodec .lazyInstance.value) {
            return ContextRecordInput_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ContextRecordInput (
            OriginContextInput_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["origin"]),
            (obj["reportedInherited"] as unknown[]).map(item => ReportedInheritance_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ContextRecordInput_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ContextRecordInput_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ContextRecordInput'
    public baboonTypeIdentifier() {
        return ContextRecordInput_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ContextRecordInput_JsonCodec())
    public static get instance(): ContextRecordInput_JsonCodec {
        return ContextRecordInput_JsonCodec.lazyInstance.value
    }
}

export class ContextRecordInput_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ContextRecordInput, writer: BaboonBinWriter): void {
        if (this !== ContextRecordInput_UEBACodec.lazyInstance.value) {
            ContextRecordInput_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                OriginContextInput_UEBACodec.instance.encode(ctx, value.origin, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 2)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.reportedInherited).length);
            for (const item of value.reportedInherited) {
                ReportedInheritance_UEBACodec.instance.encode(ctx, item, buffer);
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
            OriginContextInput_UEBACodec.instance.encode(ctx, value.origin, writer);
            BinTools.writeI32(writer, Array.from(value.reportedInherited).length);
            for (const item of value.reportedInherited) {
                ReportedInheritance_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ContextRecordInput {
        if (this !== ContextRecordInput_UEBACodec .lazyInstance.value) {
            return ContextRecordInput_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const origin = OriginContextInput_UEBACodec.instance.decode(ctx, reader);
        const reportedInherited = Array.from({ length: BinTools.readCount(reader) }, () => ReportedInheritance_UEBACodec.instance.decode(ctx, reader));
        return new ContextRecordInput(
            origin,
            reportedInherited,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ContextRecordInput_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ContextRecordInput_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ContextRecordInput'
    public baboonTypeIdentifier() {
        return ContextRecordInput_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ContextRecordInput_UEBACodec())
    public static get instance(): ContextRecordInput_UEBACodec {
        return ContextRecordInput_UEBACodec.lazyInstance.value
    }
}