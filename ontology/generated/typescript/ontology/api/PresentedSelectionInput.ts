import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Target, Target_JsonCodec, Target_UEBACodec} from './Target.js'

export type PresentedSelectionInput = PresentedSelectionInput_Whole | PresentedSelectionInput_Alternative

export const PresentedSelectionInput = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'ontology.api',
    BaboonTypeIdentifier: 'ontology.api/:#PresentedSelectionInput',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'ontology.api/:#PresentedSelectionInput',
    jsonCodec(): PresentedSelectionInput_JsonCodec {
        return PresentedSelectionInput_JsonCodec.instance
    },
    binCodec(): PresentedSelectionInput_UEBACodec {
        return PresentedSelectionInput_UEBACodec.instance
    }
} as const

export class PresentedSelectionInput_Whole implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#PresentedSelectionInput]#Whole' as const;
    private readonly _target: Target;

    constructor(target: Target) {
        this._target = target
    }

    public get target(): Target {
        return this._target;
    }

    public toJSON(): Record<string, unknown> {
        return {
            target: this._target
        };
    }

    public with(overrides: {target?: Target}): PresentedSelectionInput_Whole {
        return new PresentedSelectionInput_Whole(
            'target' in overrides ? overrides.target! : this._target
        );
    }

    public static fromPlain(obj: {target: Target}): PresentedSelectionInput_Whole {
        return new PresentedSelectionInput_Whole(
            obj.target
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return PresentedSelectionInput_Whole.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return PresentedSelectionInput_Whole.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#PresentedSelectionInput]#Whole'
    public baboonTypeIdentifier() {
        return PresentedSelectionInput_Whole.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return PresentedSelectionInput_Whole.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return PresentedSelectionInput_Whole.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return PresentedSelectionInput_Whole.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#PresentedSelectionInput'
    public baboonAdtTypeIdentifier() {
        return PresentedSelectionInput_Whole.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): PresentedSelectionInput_Whole_JsonCodec {
        return PresentedSelectionInput_Whole_JsonCodec.instance
    }
    public static binCodec(): PresentedSelectionInput_Whole_UEBACodec {
        return PresentedSelectionInput_Whole_UEBACodec.instance
    }
}

export class PresentedSelectionInput_Whole_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PresentedSelectionInput_Whole): unknown {
        if (this !== PresentedSelectionInput_Whole_JsonCodec.lazyInstance.value) {
          return PresentedSelectionInput_Whole_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "target": Target_JsonCodec.instance.encode(BaboonCodecContext.Default, value.target),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PresentedSelectionInput_Whole {
        if (this !== PresentedSelectionInput_Whole_JsonCodec .lazyInstance.value) {
            return PresentedSelectionInput_Whole_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new PresentedSelectionInput_Whole (
            Target_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["target"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return PresentedSelectionInput_Whole_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return PresentedSelectionInput_Whole_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#PresentedSelectionInput]#Whole'
    public baboonTypeIdentifier() {
        return PresentedSelectionInput_Whole_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#PresentedSelectionInput'
    public baboonAdtTypeIdentifier() {
        return PresentedSelectionInput_Whole_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PresentedSelectionInput_Whole_JsonCodec())
    public static get instance(): PresentedSelectionInput_Whole_JsonCodec {
        return PresentedSelectionInput_Whole_JsonCodec.lazyInstance.value
    }
}

export class PresentedSelectionInput_Whole_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PresentedSelectionInput_Whole, writer: BaboonBinWriter): void {
        if (this !== PresentedSelectionInput_Whole_UEBACodec.lazyInstance.value) {
            PresentedSelectionInput_Whole_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Target_UEBACodec.instance.encode(ctx, value.target, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Target_UEBACodec.instance.encode(ctx, value.target, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PresentedSelectionInput_Whole {
        if (this !== PresentedSelectionInput_Whole_UEBACodec .lazyInstance.value) {
            return PresentedSelectionInput_Whole_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const target = Target_UEBACodec.instance.decode(ctx, reader);
        return new PresentedSelectionInput_Whole(
            target,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return PresentedSelectionInput_Whole_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return PresentedSelectionInput_Whole_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#PresentedSelectionInput]#Whole'
    public baboonTypeIdentifier() {
        return PresentedSelectionInput_Whole_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#PresentedSelectionInput'
    public baboonAdtTypeIdentifier() {
        return PresentedSelectionInput_Whole_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PresentedSelectionInput_Whole_UEBACodec())
    public static get instance(): PresentedSelectionInput_Whole_UEBACodec {
        return PresentedSelectionInput_Whole_UEBACodec.lazyInstance.value
    }
}

export class PresentedSelectionInput_Alternative implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#PresentedSelectionInput]#Alternative' as const;
    private readonly _target: Target;
    private readonly _definition: Target;
    private readonly _index: number;
    private readonly _label: string;

    constructor(target: Target, definition: Target, index: number, label: string) {
        this._target = target
        this._definition = definition
        this._index = index
        this._label = label
    }

    public get target(): Target {
        return this._target;
    }
    public get definition(): Target {
        return this._definition;
    }
    public get index(): number {
        return this._index;
    }
    public get label(): string {
        return this._label;
    }

    public toJSON(): Record<string, unknown> {
        return {
            target: this._target,
            definition: this._definition,
            index: this._index,
            label: this._label
        };
    }

    public with(overrides: {target?: Target; definition?: Target; index?: number; label?: string}): PresentedSelectionInput_Alternative {
        return new PresentedSelectionInput_Alternative(
            'target' in overrides ? overrides.target! : this._target,
            'definition' in overrides ? overrides.definition! : this._definition,
            'index' in overrides ? overrides.index! : this._index,
            'label' in overrides ? overrides.label! : this._label
        );
    }

    public static fromPlain(obj: {target: Target; definition: Target; index: number; label: string}): PresentedSelectionInput_Alternative {
        return new PresentedSelectionInput_Alternative(
            obj.target,
            obj.definition,
            obj.index,
            obj.label
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return PresentedSelectionInput_Alternative.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return PresentedSelectionInput_Alternative.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#PresentedSelectionInput]#Alternative'
    public baboonTypeIdentifier() {
        return PresentedSelectionInput_Alternative.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return PresentedSelectionInput_Alternative.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return PresentedSelectionInput_Alternative.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return PresentedSelectionInput_Alternative.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#PresentedSelectionInput'
    public baboonAdtTypeIdentifier() {
        return PresentedSelectionInput_Alternative.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): PresentedSelectionInput_Alternative_JsonCodec {
        return PresentedSelectionInput_Alternative_JsonCodec.instance
    }
    public static binCodec(): PresentedSelectionInput_Alternative_UEBACodec {
        return PresentedSelectionInput_Alternative_UEBACodec.instance
    }
}

export class PresentedSelectionInput_Alternative_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PresentedSelectionInput_Alternative): unknown {
        if (this !== PresentedSelectionInput_Alternative_JsonCodec.lazyInstance.value) {
          return PresentedSelectionInput_Alternative_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "target": Target_JsonCodec.instance.encode(BaboonCodecContext.Default, value.target),
            "definition": Target_JsonCodec.instance.encode(BaboonCodecContext.Default, value.definition),
            "index": value.index,
            "label": value.label,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PresentedSelectionInput_Alternative {
        if (this !== PresentedSelectionInput_Alternative_JsonCodec .lazyInstance.value) {
            return PresentedSelectionInput_Alternative_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new PresentedSelectionInput_Alternative (
            Target_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["target"]),
            Target_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["definition"]),
            BaboonJsonDecode.i32(obj["index"]),
            obj["label"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return PresentedSelectionInput_Alternative_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return PresentedSelectionInput_Alternative_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#PresentedSelectionInput]#Alternative'
    public baboonTypeIdentifier() {
        return PresentedSelectionInput_Alternative_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#PresentedSelectionInput'
    public baboonAdtTypeIdentifier() {
        return PresentedSelectionInput_Alternative_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PresentedSelectionInput_Alternative_JsonCodec())
    public static get instance(): PresentedSelectionInput_Alternative_JsonCodec {
        return PresentedSelectionInput_Alternative_JsonCodec.lazyInstance.value
    }
}

export class PresentedSelectionInput_Alternative_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PresentedSelectionInput_Alternative, writer: BaboonBinWriter): void {
        if (this !== PresentedSelectionInput_Alternative_UEBACodec.lazyInstance.value) {
            PresentedSelectionInput_Alternative_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Target_UEBACodec.instance.encode(ctx, value.target, buffer);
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
                Target_UEBACodec.instance.encode(ctx, value.definition, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.index);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.label);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Target_UEBACodec.instance.encode(ctx, value.target, writer);
            Target_UEBACodec.instance.encode(ctx, value.definition, writer);
            BinTools.writeI32(writer, value.index);
            BinTools.writeString(writer, value.label);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PresentedSelectionInput_Alternative {
        if (this !== PresentedSelectionInput_Alternative_UEBACodec .lazyInstance.value) {
            return PresentedSelectionInput_Alternative_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const target = Target_UEBACodec.instance.decode(ctx, reader);
        const definition = Target_UEBACodec.instance.decode(ctx, reader);
        const index = BinTools.readI32(reader);
        const label = BinTools.readString(reader);
        return new PresentedSelectionInput_Alternative(
            target,
            definition,
            index,
            label,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return PresentedSelectionInput_Alternative_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return PresentedSelectionInput_Alternative_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#PresentedSelectionInput]#Alternative'
    public baboonTypeIdentifier() {
        return PresentedSelectionInput_Alternative_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#PresentedSelectionInput'
    public baboonAdtTypeIdentifier() {
        return PresentedSelectionInput_Alternative_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PresentedSelectionInput_Alternative_UEBACodec())
    public static get instance(): PresentedSelectionInput_Alternative_UEBACodec {
        return PresentedSelectionInput_Alternative_UEBACodec.lazyInstance.value
    }
}


export class PresentedSelectionInput_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PresentedSelectionInput): unknown {
        if (this !== PresentedSelectionInput_JsonCodec.lazyInstance.value) {
          return PresentedSelectionInput_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof PresentedSelectionInput_Whole) {
                return { "Whole": PresentedSelectionInput_Whole_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof PresentedSelectionInput_Alternative) {
                return { "Alternative": PresentedSelectionInput_Alternative_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PresentedSelectionInput {
        if (this !== PresentedSelectionInput_JsonCodec .lazyInstance.value) {
            return PresentedSelectionInput_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Whole": return PresentedSelectionInput_Whole_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Alternative": return PresentedSelectionInput_Alternative_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return PresentedSelectionInput_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return PresentedSelectionInput_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#PresentedSelectionInput'
    public baboonTypeIdentifier() {
        return PresentedSelectionInput_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#PresentedSelectionInput'
    public baboonAdtTypeIdentifier() {
        return PresentedSelectionInput_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PresentedSelectionInput_JsonCodec())
    public static get instance(): PresentedSelectionInput_JsonCodec {
        return PresentedSelectionInput_JsonCodec.lazyInstance.value
    }
}

export class PresentedSelectionInput_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PresentedSelectionInput, writer: BaboonBinWriter): void {
        if (this !== PresentedSelectionInput_UEBACodec.lazyInstance.value) {
            PresentedSelectionInput_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof PresentedSelectionInput_Whole) {
                BinTools.writeByte(writer, 0);
                PresentedSelectionInput_Whole_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof PresentedSelectionInput_Alternative) {
                BinTools.writeByte(writer, 1);
                PresentedSelectionInput_Alternative_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PresentedSelectionInput {
        if (this !== PresentedSelectionInput_UEBACodec .lazyInstance.value) {
            return PresentedSelectionInput_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return PresentedSelectionInput_Whole_UEBACodec.instance.decode(ctx, reader)
                case 1: return PresentedSelectionInput_Alternative_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return PresentedSelectionInput_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return PresentedSelectionInput_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#PresentedSelectionInput'
    public baboonTypeIdentifier() {
        return PresentedSelectionInput_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#PresentedSelectionInput'
    public baboonAdtTypeIdentifier() {
        return PresentedSelectionInput_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PresentedSelectionInput_UEBACodec())
    public static get instance(): PresentedSelectionInput_UEBACodec {
        return PresentedSelectionInput_UEBACodec.lazyInstance.value
    }
}