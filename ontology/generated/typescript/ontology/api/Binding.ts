import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Provenance, Provenance_JsonCodec, Provenance_UEBACodec} from './Provenance.js'
import {Ref, Ref_JsonCodec, Ref_UEBACodec} from './Ref.js'

export class Binding implements BaboonGeneratedLatest {
    private readonly _ref: Ref;
    private readonly _scope: string;
    private readonly _definition: Ref;
    private readonly _context: Array<Ref>;
    private readonly _workContext: string;
    private readonly _provenance: Provenance;

    constructor(ref: Ref, scope: string, definition: Ref, context: Array<Ref>, workContext: string, provenance: Provenance) {
        this._ref = ref
        this._scope = scope
        this._definition = definition
        this._context = context
        this._workContext = workContext
        this._provenance = provenance
    }

    public get ref(): Ref {
        return this._ref;
    }
    public get scope(): string {
        return this._scope;
    }
    public get definition(): Ref {
        return this._definition;
    }
    public get context(): Array<Ref> {
        return this._context;
    }
    public get workContext(): string {
        return this._workContext;
    }
    public get provenance(): Provenance {
        return this._provenance;
    }

    public toJSON(): Record<string, unknown> {
        return {
            ref: this._ref,
            scope: this._scope,
            definition: this._definition,
            context: this._context,
            workContext: this._workContext,
            provenance: this._provenance
        };
    }

    public with(overrides: {ref?: Ref; scope?: string; definition?: Ref; context?: Array<Ref>; workContext?: string; provenance?: Provenance}): Binding {
        return new Binding(
            'ref' in overrides ? overrides.ref! : this._ref,
            'scope' in overrides ? overrides.scope! : this._scope,
            'definition' in overrides ? overrides.definition! : this._definition,
            'context' in overrides ? overrides.context! : this._context,
            'workContext' in overrides ? overrides.workContext! : this._workContext,
            'provenance' in overrides ? overrides.provenance! : this._provenance
        );
    }

    public static fromPlain(obj: {ref: Ref; scope: string; definition: Ref; context: Array<Ref>; workContext: string; provenance: Provenance}): Binding {
        return new Binding(
            obj.ref,
            obj.scope,
            obj.definition,
            obj.context,
            obj.workContext,
            obj.provenance
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Binding.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Binding.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Binding'
    public baboonTypeIdentifier() {
        return Binding.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Binding.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Binding.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Binding.BaboonMinReaderVersions
    }
    public static jsonCodec(): Binding_JsonCodec {
        return Binding_JsonCodec.instance
    }
    public static binCodec(): Binding_UEBACodec {
        return Binding_UEBACodec.instance
    }
}

export class Binding_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Binding): unknown {
        if (this !== Binding_JsonCodec.lazyInstance.value) {
          return Binding_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "ref": Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.ref),
            "scope": value.scope,
            "definition": Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.definition),
            "context": Array.from(value.context).map(item => Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "workContext": value.workContext,
            "provenance": Provenance_JsonCodec.instance.encode(BaboonCodecContext.Default, value.provenance),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Binding {
        if (this !== Binding_JsonCodec .lazyInstance.value) {
            return Binding_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Binding (
            Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["ref"]),
            obj["scope"] as string,
            Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["definition"]),
            (obj["context"] as unknown[]).map(item => Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["workContext"] as string,
            Provenance_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["provenance"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Binding_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Binding_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Binding'
    public baboonTypeIdentifier() {
        return Binding_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Binding_JsonCodec())
    public static get instance(): Binding_JsonCodec {
        return Binding_JsonCodec.lazyInstance.value
    }
}

export class Binding_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Binding, writer: BaboonBinWriter): void {
        if (this !== Binding_UEBACodec.lazyInstance.value) {
            Binding_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                Ref_UEBACodec.instance.encode(ctx, value.ref, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 21)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.scope);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Ref_UEBACodec.instance.encode(ctx, value.definition, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 21)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.context).length);
            for (const item of value.context) {
                Ref_UEBACodec.instance.encode(ctx, item, buffer);
            }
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
                BinTools.writeString(buffer, value.workContext);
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
                Provenance_UEBACodec.instance.encode(ctx, value.provenance, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Ref_UEBACodec.instance.encode(ctx, value.ref, writer);
            BinTools.writeString(writer, value.scope);
            Ref_UEBACodec.instance.encode(ctx, value.definition, writer);
            BinTools.writeI32(writer, Array.from(value.context).length);
            for (const item of value.context) {
                Ref_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeString(writer, value.workContext);
            Provenance_UEBACodec.instance.encode(ctx, value.provenance, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Binding {
        if (this !== Binding_UEBACodec .lazyInstance.value) {
            return Binding_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const ref = Ref_UEBACodec.instance.decode(ctx, reader);
        const scope = BinTools.readString(reader);
        const definition = Ref_UEBACodec.instance.decode(ctx, reader);
        const context = Array.from({ length: BinTools.readCount(reader) }, () => Ref_UEBACodec.instance.decode(ctx, reader));
        const workContext = BinTools.readString(reader);
        const provenance = Provenance_UEBACodec.instance.decode(ctx, reader);
        return new Binding(
            ref,
            scope,
            definition,
            context,
            workContext,
            provenance,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Binding_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Binding_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Binding'
    public baboonTypeIdentifier() {
        return Binding_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Binding_UEBACodec())
    public static get instance(): Binding_UEBACodec {
        return Binding_UEBACodec.lazyInstance.value
    }
}