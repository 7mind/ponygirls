import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Target, Target_JsonCodec, Target_UEBACodec} from './Target.js'

export type ApplicabilityContextInput = ApplicabilityContextInput_Capture | ApplicabilityContextInput_Subject

export const ApplicabilityContextInput = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'ontology.api',
    BaboonTypeIdentifier: 'ontology.api/:#ApplicabilityContextInput',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'ontology.api/:#ApplicabilityContextInput',
    jsonCodec(): ApplicabilityContextInput_JsonCodec {
        return ApplicabilityContextInput_JsonCodec.instance
    },
    binCodec(): ApplicabilityContextInput_UEBACodec {
        return ApplicabilityContextInput_UEBACodec.instance
    }
} as const

export class ApplicabilityContextInput_Capture implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#ApplicabilityContextInput]#Capture' as const;
    private readonly _source: Target;

    constructor(source: Target) {
        this._source = source
    }

    public get source(): Target {
        return this._source;
    }

    public toJSON(): Record<string, unknown> {
        return {
            source: this._source
        };
    }

    public with(overrides: {source?: Target}): ApplicabilityContextInput_Capture {
        return new ApplicabilityContextInput_Capture(
            'source' in overrides ? overrides.source! : this._source
        );
    }

    public static fromPlain(obj: {source: Target}): ApplicabilityContextInput_Capture {
        return new ApplicabilityContextInput_Capture(
            obj.source
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ApplicabilityContextInput_Capture.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ApplicabilityContextInput_Capture.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#ApplicabilityContextInput]#Capture'
    public baboonTypeIdentifier() {
        return ApplicabilityContextInput_Capture.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ApplicabilityContextInput_Capture.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ApplicabilityContextInput_Capture.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ApplicabilityContextInput_Capture.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#ApplicabilityContextInput'
    public baboonAdtTypeIdentifier() {
        return ApplicabilityContextInput_Capture.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ApplicabilityContextInput_Capture_JsonCodec {
        return ApplicabilityContextInput_Capture_JsonCodec.instance
    }
    public static binCodec(): ApplicabilityContextInput_Capture_UEBACodec {
        return ApplicabilityContextInput_Capture_UEBACodec.instance
    }
}

export class ApplicabilityContextInput_Capture_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ApplicabilityContextInput_Capture): unknown {
        if (this !== ApplicabilityContextInput_Capture_JsonCodec.lazyInstance.value) {
          return ApplicabilityContextInput_Capture_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "source": Target_JsonCodec.instance.encode(BaboonCodecContext.Default, value.source),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ApplicabilityContextInput_Capture {
        if (this !== ApplicabilityContextInput_Capture_JsonCodec .lazyInstance.value) {
            return ApplicabilityContextInput_Capture_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ApplicabilityContextInput_Capture (
            Target_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["source"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ApplicabilityContextInput_Capture_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ApplicabilityContextInput_Capture_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#ApplicabilityContextInput]#Capture'
    public baboonTypeIdentifier() {
        return ApplicabilityContextInput_Capture_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#ApplicabilityContextInput'
    public baboonAdtTypeIdentifier() {
        return ApplicabilityContextInput_Capture_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ApplicabilityContextInput_Capture_JsonCodec())
    public static get instance(): ApplicabilityContextInput_Capture_JsonCodec {
        return ApplicabilityContextInput_Capture_JsonCodec.lazyInstance.value
    }
}

export class ApplicabilityContextInput_Capture_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ApplicabilityContextInput_Capture, writer: BaboonBinWriter): void {
        if (this !== ApplicabilityContextInput_Capture_UEBACodec.lazyInstance.value) {
            ApplicabilityContextInput_Capture_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Target_UEBACodec.instance.encode(ctx, value.source, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Target_UEBACodec.instance.encode(ctx, value.source, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ApplicabilityContextInput_Capture {
        if (this !== ApplicabilityContextInput_Capture_UEBACodec .lazyInstance.value) {
            return ApplicabilityContextInput_Capture_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const source = Target_UEBACodec.instance.decode(ctx, reader);
        return new ApplicabilityContextInput_Capture(
            source,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ApplicabilityContextInput_Capture_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ApplicabilityContextInput_Capture_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#ApplicabilityContextInput]#Capture'
    public baboonTypeIdentifier() {
        return ApplicabilityContextInput_Capture_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#ApplicabilityContextInput'
    public baboonAdtTypeIdentifier() {
        return ApplicabilityContextInput_Capture_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ApplicabilityContextInput_Capture_UEBACodec())
    public static get instance(): ApplicabilityContextInput_Capture_UEBACodec {
        return ApplicabilityContextInput_Capture_UEBACodec.lazyInstance.value
    }
}

export class ApplicabilityContextInput_Subject implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#ApplicabilityContextInput]#Subject' as const;
    private readonly _ref: Target;

    constructor(ref: Target) {
        this._ref = ref
    }

    public get ref(): Target {
        return this._ref;
    }

    public toJSON(): Record<string, unknown> {
        return {
            ref: this._ref
        };
    }

    public with(overrides: {ref?: Target}): ApplicabilityContextInput_Subject {
        return new ApplicabilityContextInput_Subject(
            'ref' in overrides ? overrides.ref! : this._ref
        );
    }

    public static fromPlain(obj: {ref: Target}): ApplicabilityContextInput_Subject {
        return new ApplicabilityContextInput_Subject(
            obj.ref
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ApplicabilityContextInput_Subject.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ApplicabilityContextInput_Subject.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#ApplicabilityContextInput]#Subject'
    public baboonTypeIdentifier() {
        return ApplicabilityContextInput_Subject.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ApplicabilityContextInput_Subject.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ApplicabilityContextInput_Subject.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ApplicabilityContextInput_Subject.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#ApplicabilityContextInput'
    public baboonAdtTypeIdentifier() {
        return ApplicabilityContextInput_Subject.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ApplicabilityContextInput_Subject_JsonCodec {
        return ApplicabilityContextInput_Subject_JsonCodec.instance
    }
    public static binCodec(): ApplicabilityContextInput_Subject_UEBACodec {
        return ApplicabilityContextInput_Subject_UEBACodec.instance
    }
}

export class ApplicabilityContextInput_Subject_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ApplicabilityContextInput_Subject): unknown {
        if (this !== ApplicabilityContextInput_Subject_JsonCodec.lazyInstance.value) {
          return ApplicabilityContextInput_Subject_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "ref": Target_JsonCodec.instance.encode(BaboonCodecContext.Default, value.ref),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ApplicabilityContextInput_Subject {
        if (this !== ApplicabilityContextInput_Subject_JsonCodec .lazyInstance.value) {
            return ApplicabilityContextInput_Subject_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ApplicabilityContextInput_Subject (
            Target_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["ref"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ApplicabilityContextInput_Subject_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ApplicabilityContextInput_Subject_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#ApplicabilityContextInput]#Subject'
    public baboonTypeIdentifier() {
        return ApplicabilityContextInput_Subject_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#ApplicabilityContextInput'
    public baboonAdtTypeIdentifier() {
        return ApplicabilityContextInput_Subject_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ApplicabilityContextInput_Subject_JsonCodec())
    public static get instance(): ApplicabilityContextInput_Subject_JsonCodec {
        return ApplicabilityContextInput_Subject_JsonCodec.lazyInstance.value
    }
}

export class ApplicabilityContextInput_Subject_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ApplicabilityContextInput_Subject, writer: BaboonBinWriter): void {
        if (this !== ApplicabilityContextInput_Subject_UEBACodec.lazyInstance.value) {
            ApplicabilityContextInput_Subject_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Target_UEBACodec.instance.encode(ctx, value.ref, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Target_UEBACodec.instance.encode(ctx, value.ref, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ApplicabilityContextInput_Subject {
        if (this !== ApplicabilityContextInput_Subject_UEBACodec .lazyInstance.value) {
            return ApplicabilityContextInput_Subject_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const ref = Target_UEBACodec.instance.decode(ctx, reader);
        return new ApplicabilityContextInput_Subject(
            ref,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ApplicabilityContextInput_Subject_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ApplicabilityContextInput_Subject_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#ApplicabilityContextInput]#Subject'
    public baboonTypeIdentifier() {
        return ApplicabilityContextInput_Subject_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#ApplicabilityContextInput'
    public baboonAdtTypeIdentifier() {
        return ApplicabilityContextInput_Subject_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ApplicabilityContextInput_Subject_UEBACodec())
    public static get instance(): ApplicabilityContextInput_Subject_UEBACodec {
        return ApplicabilityContextInput_Subject_UEBACodec.lazyInstance.value
    }
}


export class ApplicabilityContextInput_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ApplicabilityContextInput): unknown {
        if (this !== ApplicabilityContextInput_JsonCodec.lazyInstance.value) {
          return ApplicabilityContextInput_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof ApplicabilityContextInput_Capture) {
                return { "Capture": ApplicabilityContextInput_Capture_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ApplicabilityContextInput_Subject) {
                return { "Subject": ApplicabilityContextInput_Subject_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ApplicabilityContextInput {
        if (this !== ApplicabilityContextInput_JsonCodec .lazyInstance.value) {
            return ApplicabilityContextInput_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Capture": return ApplicabilityContextInput_Capture_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Subject": return ApplicabilityContextInput_Subject_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ApplicabilityContextInput_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ApplicabilityContextInput_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ApplicabilityContextInput'
    public baboonTypeIdentifier() {
        return ApplicabilityContextInput_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#ApplicabilityContextInput'
    public baboonAdtTypeIdentifier() {
        return ApplicabilityContextInput_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ApplicabilityContextInput_JsonCodec())
    public static get instance(): ApplicabilityContextInput_JsonCodec {
        return ApplicabilityContextInput_JsonCodec.lazyInstance.value
    }
}

export class ApplicabilityContextInput_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ApplicabilityContextInput, writer: BaboonBinWriter): void {
        if (this !== ApplicabilityContextInput_UEBACodec.lazyInstance.value) {
            ApplicabilityContextInput_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof ApplicabilityContextInput_Capture) {
                BinTools.writeByte(writer, 0);
                ApplicabilityContextInput_Capture_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ApplicabilityContextInput_Subject) {
                BinTools.writeByte(writer, 1);
                ApplicabilityContextInput_Subject_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ApplicabilityContextInput {
        if (this !== ApplicabilityContextInput_UEBACodec .lazyInstance.value) {
            return ApplicabilityContextInput_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return ApplicabilityContextInput_Capture_UEBACodec.instance.decode(ctx, reader)
                case 1: return ApplicabilityContextInput_Subject_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ApplicabilityContextInput_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ApplicabilityContextInput_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ApplicabilityContextInput'
    public baboonTypeIdentifier() {
        return ApplicabilityContextInput_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#ApplicabilityContextInput'
    public baboonAdtTypeIdentifier() {
        return ApplicabilityContextInput_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ApplicabilityContextInput_UEBACodec())
    public static get instance(): ApplicabilityContextInput_UEBACodec {
        return ApplicabilityContextInput_UEBACodec.lazyInstance.value
    }
}