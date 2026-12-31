import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Ref, Ref_JsonCodec, Ref_UEBACodec} from './Ref.js'

export type InheritanceAnchor = InheritanceAnchor_ReportedEpoch | InheritanceAnchor_ReportedParent

export const InheritanceAnchor = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'ontology.api',
    BaboonTypeIdentifier: 'ontology.api/:#InheritanceAnchor',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'ontology.api/:#InheritanceAnchor',
    jsonCodec(): InheritanceAnchor_JsonCodec {
        return InheritanceAnchor_JsonCodec.instance
    },
    binCodec(): InheritanceAnchor_UEBACodec {
        return InheritanceAnchor_UEBACodec.instance
    }
} as const

export class InheritanceAnchor_ReportedEpoch implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#InheritanceAnchor]#ReportedEpoch' as const;
    private readonly _source: Ref;
    private readonly _epoch: string;

    constructor(source: Ref, epoch: string) {
        this._source = source
        this._epoch = epoch
    }

    public get source(): Ref {
        return this._source;
    }
    public get epoch(): string {
        return this._epoch;
    }

    public toJSON(): Record<string, unknown> {
        return {
            source: this._source,
            epoch: this._epoch
        };
    }

    public with(overrides: {source?: Ref; epoch?: string}): InheritanceAnchor_ReportedEpoch {
        return new InheritanceAnchor_ReportedEpoch(
            'source' in overrides ? overrides.source! : this._source,
            'epoch' in overrides ? overrides.epoch! : this._epoch
        );
    }

    public static fromPlain(obj: {source: Ref; epoch: string}): InheritanceAnchor_ReportedEpoch {
        return new InheritanceAnchor_ReportedEpoch(
            obj.source,
            obj.epoch
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return InheritanceAnchor_ReportedEpoch.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return InheritanceAnchor_ReportedEpoch.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#InheritanceAnchor]#ReportedEpoch'
    public baboonTypeIdentifier() {
        return InheritanceAnchor_ReportedEpoch.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return InheritanceAnchor_ReportedEpoch.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return InheritanceAnchor_ReportedEpoch.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return InheritanceAnchor_ReportedEpoch.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#InheritanceAnchor'
    public baboonAdtTypeIdentifier() {
        return InheritanceAnchor_ReportedEpoch.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): InheritanceAnchor_ReportedEpoch_JsonCodec {
        return InheritanceAnchor_ReportedEpoch_JsonCodec.instance
    }
    public static binCodec(): InheritanceAnchor_ReportedEpoch_UEBACodec {
        return InheritanceAnchor_ReportedEpoch_UEBACodec.instance
    }
}

export class InheritanceAnchor_ReportedEpoch_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: InheritanceAnchor_ReportedEpoch): unknown {
        if (this !== InheritanceAnchor_ReportedEpoch_JsonCodec.lazyInstance.value) {
          return InheritanceAnchor_ReportedEpoch_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "source": Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.source),
            "epoch": value.epoch,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): InheritanceAnchor_ReportedEpoch {
        if (this !== InheritanceAnchor_ReportedEpoch_JsonCodec .lazyInstance.value) {
            return InheritanceAnchor_ReportedEpoch_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new InheritanceAnchor_ReportedEpoch (
            Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["source"]),
            obj["epoch"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return InheritanceAnchor_ReportedEpoch_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return InheritanceAnchor_ReportedEpoch_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#InheritanceAnchor]#ReportedEpoch'
    public baboonTypeIdentifier() {
        return InheritanceAnchor_ReportedEpoch_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#InheritanceAnchor'
    public baboonAdtTypeIdentifier() {
        return InheritanceAnchor_ReportedEpoch_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new InheritanceAnchor_ReportedEpoch_JsonCodec())
    public static get instance(): InheritanceAnchor_ReportedEpoch_JsonCodec {
        return InheritanceAnchor_ReportedEpoch_JsonCodec.lazyInstance.value
    }
}

export class InheritanceAnchor_ReportedEpoch_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: InheritanceAnchor_ReportedEpoch, writer: BaboonBinWriter): void {
        if (this !== InheritanceAnchor_ReportedEpoch_UEBACodec.lazyInstance.value) {
            InheritanceAnchor_ReportedEpoch_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                Ref_UEBACodec.instance.encode(ctx, value.source, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 21)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.epoch);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Ref_UEBACodec.instance.encode(ctx, value.source, writer);
            BinTools.writeUuid(writer, value.epoch);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): InheritanceAnchor_ReportedEpoch {
        if (this !== InheritanceAnchor_ReportedEpoch_UEBACodec .lazyInstance.value) {
            return InheritanceAnchor_ReportedEpoch_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const source = Ref_UEBACodec.instance.decode(ctx, reader);
        const epoch = BinTools.readUuid(reader);
        return new InheritanceAnchor_ReportedEpoch(
            source,
            epoch,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return InheritanceAnchor_ReportedEpoch_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return InheritanceAnchor_ReportedEpoch_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#InheritanceAnchor]#ReportedEpoch'
    public baboonTypeIdentifier() {
        return InheritanceAnchor_ReportedEpoch_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#InheritanceAnchor'
    public baboonAdtTypeIdentifier() {
        return InheritanceAnchor_ReportedEpoch_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new InheritanceAnchor_ReportedEpoch_UEBACodec())
    public static get instance(): InheritanceAnchor_ReportedEpoch_UEBACodec {
        return InheritanceAnchor_ReportedEpoch_UEBACodec.lazyInstance.value
    }
}

export class InheritanceAnchor_ReportedParent implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#InheritanceAnchor]#ReportedParent' as const;
    private readonly _source: Ref;
    private readonly _epoch: string;

    constructor(source: Ref, epoch: string) {
        this._source = source
        this._epoch = epoch
    }

    public get source(): Ref {
        return this._source;
    }
    public get epoch(): string {
        return this._epoch;
    }

    public toJSON(): Record<string, unknown> {
        return {
            source: this._source,
            epoch: this._epoch
        };
    }

    public with(overrides: {source?: Ref; epoch?: string}): InheritanceAnchor_ReportedParent {
        return new InheritanceAnchor_ReportedParent(
            'source' in overrides ? overrides.source! : this._source,
            'epoch' in overrides ? overrides.epoch! : this._epoch
        );
    }

    public static fromPlain(obj: {source: Ref; epoch: string}): InheritanceAnchor_ReportedParent {
        return new InheritanceAnchor_ReportedParent(
            obj.source,
            obj.epoch
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return InheritanceAnchor_ReportedParent.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return InheritanceAnchor_ReportedParent.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#InheritanceAnchor]#ReportedParent'
    public baboonTypeIdentifier() {
        return InheritanceAnchor_ReportedParent.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return InheritanceAnchor_ReportedParent.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return InheritanceAnchor_ReportedParent.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return InheritanceAnchor_ReportedParent.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#InheritanceAnchor'
    public baboonAdtTypeIdentifier() {
        return InheritanceAnchor_ReportedParent.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): InheritanceAnchor_ReportedParent_JsonCodec {
        return InheritanceAnchor_ReportedParent_JsonCodec.instance
    }
    public static binCodec(): InheritanceAnchor_ReportedParent_UEBACodec {
        return InheritanceAnchor_ReportedParent_UEBACodec.instance
    }
}

export class InheritanceAnchor_ReportedParent_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: InheritanceAnchor_ReportedParent): unknown {
        if (this !== InheritanceAnchor_ReportedParent_JsonCodec.lazyInstance.value) {
          return InheritanceAnchor_ReportedParent_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "source": Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.source),
            "epoch": value.epoch,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): InheritanceAnchor_ReportedParent {
        if (this !== InheritanceAnchor_ReportedParent_JsonCodec .lazyInstance.value) {
            return InheritanceAnchor_ReportedParent_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new InheritanceAnchor_ReportedParent (
            Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["source"]),
            obj["epoch"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return InheritanceAnchor_ReportedParent_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return InheritanceAnchor_ReportedParent_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#InheritanceAnchor]#ReportedParent'
    public baboonTypeIdentifier() {
        return InheritanceAnchor_ReportedParent_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#InheritanceAnchor'
    public baboonAdtTypeIdentifier() {
        return InheritanceAnchor_ReportedParent_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new InheritanceAnchor_ReportedParent_JsonCodec())
    public static get instance(): InheritanceAnchor_ReportedParent_JsonCodec {
        return InheritanceAnchor_ReportedParent_JsonCodec.lazyInstance.value
    }
}

export class InheritanceAnchor_ReportedParent_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: InheritanceAnchor_ReportedParent, writer: BaboonBinWriter): void {
        if (this !== InheritanceAnchor_ReportedParent_UEBACodec.lazyInstance.value) {
            InheritanceAnchor_ReportedParent_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                Ref_UEBACodec.instance.encode(ctx, value.source, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 21)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.epoch);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Ref_UEBACodec.instance.encode(ctx, value.source, writer);
            BinTools.writeUuid(writer, value.epoch);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): InheritanceAnchor_ReportedParent {
        if (this !== InheritanceAnchor_ReportedParent_UEBACodec .lazyInstance.value) {
            return InheritanceAnchor_ReportedParent_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const source = Ref_UEBACodec.instance.decode(ctx, reader);
        const epoch = BinTools.readUuid(reader);
        return new InheritanceAnchor_ReportedParent(
            source,
            epoch,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return InheritanceAnchor_ReportedParent_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return InheritanceAnchor_ReportedParent_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#InheritanceAnchor]#ReportedParent'
    public baboonTypeIdentifier() {
        return InheritanceAnchor_ReportedParent_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#InheritanceAnchor'
    public baboonAdtTypeIdentifier() {
        return InheritanceAnchor_ReportedParent_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new InheritanceAnchor_ReportedParent_UEBACodec())
    public static get instance(): InheritanceAnchor_ReportedParent_UEBACodec {
        return InheritanceAnchor_ReportedParent_UEBACodec.lazyInstance.value
    }
}


export class InheritanceAnchor_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: InheritanceAnchor): unknown {
        if (this !== InheritanceAnchor_JsonCodec.lazyInstance.value) {
          return InheritanceAnchor_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof InheritanceAnchor_ReportedEpoch) {
                return { "ReportedEpoch": InheritanceAnchor_ReportedEpoch_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof InheritanceAnchor_ReportedParent) {
                return { "ReportedParent": InheritanceAnchor_ReportedParent_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): InheritanceAnchor {
        if (this !== InheritanceAnchor_JsonCodec .lazyInstance.value) {
            return InheritanceAnchor_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "ReportedEpoch": return InheritanceAnchor_ReportedEpoch_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ReportedParent": return InheritanceAnchor_ReportedParent_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return InheritanceAnchor_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return InheritanceAnchor_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#InheritanceAnchor'
    public baboonTypeIdentifier() {
        return InheritanceAnchor_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#InheritanceAnchor'
    public baboonAdtTypeIdentifier() {
        return InheritanceAnchor_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new InheritanceAnchor_JsonCodec())
    public static get instance(): InheritanceAnchor_JsonCodec {
        return InheritanceAnchor_JsonCodec.lazyInstance.value
    }
}

export class InheritanceAnchor_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: InheritanceAnchor, writer: BaboonBinWriter): void {
        if (this !== InheritanceAnchor_UEBACodec.lazyInstance.value) {
            InheritanceAnchor_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof InheritanceAnchor_ReportedEpoch) {
                BinTools.writeByte(writer, 0);
                InheritanceAnchor_ReportedEpoch_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof InheritanceAnchor_ReportedParent) {
                BinTools.writeByte(writer, 1);
                InheritanceAnchor_ReportedParent_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): InheritanceAnchor {
        if (this !== InheritanceAnchor_UEBACodec .lazyInstance.value) {
            return InheritanceAnchor_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return InheritanceAnchor_ReportedEpoch_UEBACodec.instance.decode(ctx, reader)
                case 1: return InheritanceAnchor_ReportedParent_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return InheritanceAnchor_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return InheritanceAnchor_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#InheritanceAnchor'
    public baboonTypeIdentifier() {
        return InheritanceAnchor_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#InheritanceAnchor'
    public baboonAdtTypeIdentifier() {
        return InheritanceAnchor_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new InheritanceAnchor_UEBACodec())
    public static get instance(): InheritanceAnchor_UEBACodec {
        return InheritanceAnchor_UEBACodec.lazyInstance.value
    }
}