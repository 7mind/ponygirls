import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ActorRecord, ActorRecord_JsonCodec, ActorRecord_UEBACodec} from './ActorRecord.js'
import {Binding, Binding_JsonCodec, Binding_UEBACodec} from './Binding.js'
import {BindingSelection, BindingSelection_JsonCodec, BindingSelection_UEBACodec} from './BindingSelection.js'
import {Definition, Definition_JsonCodec, Definition_UEBACodec} from './Definition.js'
import {Relation, Relation_JsonCodec, Relation_UEBACodec} from './Relation.js'
import {StateEvent, StateEvent_JsonCodec, StateEvent_UEBACodec} from './StateEvent.js'

export class GraphSnapshot implements BaboonGeneratedLatest {
    private readonly _scope: string;
    private readonly _generation: bigint;
    private readonly _coveredFrontier: bigint;
    private readonly _sourceFrontier: bigint;
    private readonly _definitions: Array<Definition>;
    private readonly _relations: Array<Relation>;
    private readonly _bindings: Array<Binding>;
    private readonly _events: Array<StateEvent>;
    private readonly _actors: Array<ActorRecord>;
    private readonly _selections: Array<BindingSelection>;

    constructor(scope: string, generation: bigint, coveredFrontier: bigint, sourceFrontier: bigint, definitions: Array<Definition>, relations: Array<Relation>, bindings: Array<Binding>, events: Array<StateEvent>, actors: Array<ActorRecord>, selections: Array<BindingSelection>) {
        this._scope = scope
        this._generation = generation
        this._coveredFrontier = coveredFrontier
        this._sourceFrontier = sourceFrontier
        this._definitions = definitions
        this._relations = relations
        this._bindings = bindings
        this._events = events
        this._actors = actors
        this._selections = selections
    }

    public get scope(): string {
        return this._scope;
    }
    public get generation(): bigint {
        return this._generation;
    }
    public get coveredFrontier(): bigint {
        return this._coveredFrontier;
    }
    public get sourceFrontier(): bigint {
        return this._sourceFrontier;
    }
    public get definitions(): Array<Definition> {
        return this._definitions;
    }
    public get relations(): Array<Relation> {
        return this._relations;
    }
    public get bindings(): Array<Binding> {
        return this._bindings;
    }
    public get events(): Array<StateEvent> {
        return this._events;
    }
    public get actors(): Array<ActorRecord> {
        return this._actors;
    }
    public get selections(): Array<BindingSelection> {
        return this._selections;
    }

    public toJSON(): Record<string, unknown> {
        return {
            scope: this._scope,
            generation: this._generation,
            coveredFrontier: this._coveredFrontier,
            sourceFrontier: this._sourceFrontier,
            definitions: this._definitions,
            relations: this._relations,
            bindings: this._bindings,
            events: this._events,
            actors: this._actors,
            selections: this._selections
        };
    }

    public with(overrides: {scope?: string; generation?: bigint; coveredFrontier?: bigint; sourceFrontier?: bigint; definitions?: Array<Definition>; relations?: Array<Relation>; bindings?: Array<Binding>; events?: Array<StateEvent>; actors?: Array<ActorRecord>; selections?: Array<BindingSelection>}): GraphSnapshot {
        return new GraphSnapshot(
            'scope' in overrides ? overrides.scope! : this._scope,
            'generation' in overrides ? overrides.generation! : this._generation,
            'coveredFrontier' in overrides ? overrides.coveredFrontier! : this._coveredFrontier,
            'sourceFrontier' in overrides ? overrides.sourceFrontier! : this._sourceFrontier,
            'definitions' in overrides ? overrides.definitions! : this._definitions,
            'relations' in overrides ? overrides.relations! : this._relations,
            'bindings' in overrides ? overrides.bindings! : this._bindings,
            'events' in overrides ? overrides.events! : this._events,
            'actors' in overrides ? overrides.actors! : this._actors,
            'selections' in overrides ? overrides.selections! : this._selections
        );
    }

    public static fromPlain(obj: {scope: string; generation: bigint; coveredFrontier: bigint; sourceFrontier: bigint; definitions: Array<Definition>; relations: Array<Relation>; bindings: Array<Binding>; events: Array<StateEvent>; actors: Array<ActorRecord>; selections: Array<BindingSelection>}): GraphSnapshot {
        return new GraphSnapshot(
            obj.scope,
            obj.generation,
            obj.coveredFrontier,
            obj.sourceFrontier,
            obj.definitions,
            obj.relations,
            obj.bindings,
            obj.events,
            obj.actors,
            obj.selections
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GraphSnapshot.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return GraphSnapshot.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#GraphSnapshot'
    public baboonTypeIdentifier() {
        return GraphSnapshot.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return GraphSnapshot.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return GraphSnapshot.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return GraphSnapshot.BaboonMinReaderVersions
    }
    public static jsonCodec(): GraphSnapshot_JsonCodec {
        return GraphSnapshot_JsonCodec.instance
    }
    public static binCodec(): GraphSnapshot_UEBACodec {
        return GraphSnapshot_UEBACodec.instance
    }
}

export class GraphSnapshot_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: GraphSnapshot): unknown {
        if (this !== GraphSnapshot_JsonCodec.lazyInstance.value) {
          return GraphSnapshot_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "scope": value.scope,
            "generation": value.generation.toString(),
            "coveredFrontier": value.coveredFrontier.toString(),
            "sourceFrontier": value.sourceFrontier.toString(),
            "definitions": Array.from(value.definitions).map(item => Definition_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "relations": Array.from(value.relations).map(item => Relation_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "bindings": Array.from(value.bindings).map(item => Binding_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "events": Array.from(value.events).map(item => StateEvent_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "actors": Array.from(value.actors).map(item => ActorRecord_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "selections": Array.from(value.selections).map(item => BindingSelection_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): GraphSnapshot {
        if (this !== GraphSnapshot_JsonCodec .lazyInstance.value) {
            return GraphSnapshot_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new GraphSnapshot (
            obj["scope"] as string,
            BaboonJsonDecode.i64(obj["generation"]),
            BaboonJsonDecode.i64(obj["coveredFrontier"]),
            BaboonJsonDecode.i64(obj["sourceFrontier"]),
            (obj["definitions"] as unknown[]).map(item => Definition_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["relations"] as unknown[]).map(item => Relation_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["bindings"] as unknown[]).map(item => Binding_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["events"] as unknown[]).map(item => StateEvent_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["actors"] as unknown[]).map(item => ActorRecord_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["selections"] as unknown[]).map(item => BindingSelection_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GraphSnapshot_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return GraphSnapshot_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#GraphSnapshot'
    public baboonTypeIdentifier() {
        return GraphSnapshot_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GraphSnapshot_JsonCodec())
    public static get instance(): GraphSnapshot_JsonCodec {
        return GraphSnapshot_JsonCodec.lazyInstance.value
    }
}

export class GraphSnapshot_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: GraphSnapshot, writer: BaboonBinWriter): void {
        if (this !== GraphSnapshot_UEBACodec.lazyInstance.value) {
            GraphSnapshot_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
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
                
                BinTools.writeI64(buffer, value.generation);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.coveredFrontier);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.sourceFrontier);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.definitions).length);
            for (const item of value.definitions) {
                Definition_UEBACodec.instance.encode(ctx, item, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.relations).length);
            for (const item of value.relations) {
                Relation_UEBACodec.instance.encode(ctx, item, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.bindings).length);
            for (const item of value.bindings) {
                Binding_UEBACodec.instance.encode(ctx, item, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.events).length);
            for (const item of value.events) {
                StateEvent_UEBACodec.instance.encode(ctx, item, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.actors).length);
            for (const item of value.actors) {
                ActorRecord_UEBACodec.instance.encode(ctx, item, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.selections).length);
            for (const item of value.selections) {
                BindingSelection_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeString(writer, value.scope);
            BinTools.writeI64(writer, value.generation);
            BinTools.writeI64(writer, value.coveredFrontier);
            BinTools.writeI64(writer, value.sourceFrontier);
            BinTools.writeI32(writer, Array.from(value.definitions).length);
            for (const item of value.definitions) {
                Definition_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.relations).length);
            for (const item of value.relations) {
                Relation_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.bindings).length);
            for (const item of value.bindings) {
                Binding_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.events).length);
            for (const item of value.events) {
                StateEvent_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.actors).length);
            for (const item of value.actors) {
                ActorRecord_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.selections).length);
            for (const item of value.selections) {
                BindingSelection_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): GraphSnapshot {
        if (this !== GraphSnapshot_UEBACodec .lazyInstance.value) {
            return GraphSnapshot_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 7);
        if (ctx.useIndices && indexCount !== 7) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const scope = BinTools.readString(reader);
        const generation = BinTools.readI64(reader);
        const coveredFrontier = BinTools.readI64(reader);
        const sourceFrontier = BinTools.readI64(reader);
        const definitions = Array.from({ length: BinTools.readCount(reader) }, () => Definition_UEBACodec.instance.decode(ctx, reader));
        const relations = Array.from({ length: BinTools.readCount(reader) }, () => Relation_UEBACodec.instance.decode(ctx, reader));
        const bindings = Array.from({ length: BinTools.readCount(reader) }, () => Binding_UEBACodec.instance.decode(ctx, reader));
        const events = Array.from({ length: BinTools.readCount(reader) }, () => StateEvent_UEBACodec.instance.decode(ctx, reader));
        const actors = Array.from({ length: BinTools.readCount(reader) }, () => ActorRecord_UEBACodec.instance.decode(ctx, reader));
        const selections = Array.from({ length: BinTools.readCount(reader) }, () => BindingSelection_UEBACodec.instance.decode(ctx, reader));
        return new GraphSnapshot(
            scope,
            generation,
            coveredFrontier,
            sourceFrontier,
            definitions,
            relations,
            bindings,
            events,
            actors,
            selections,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GraphSnapshot_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return GraphSnapshot_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#GraphSnapshot'
    public baboonTypeIdentifier() {
        return GraphSnapshot_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GraphSnapshot_UEBACodec())
    public static get instance(): GraphSnapshot_UEBACodec {
        return GraphSnapshot_UEBACodec.lazyInstance.value
    }
}