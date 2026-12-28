'use strict'

// A minimal loopback-only protocol peer, not a Minecraft game server. It sends
// a join and position, then emits one chat message only after seeing movement.
const mc = require('minecraft-protocol')
const data = require('minecraft-data')('1.20.4')
const nbt = require('prismarine-nbt')

const server = mc.createServer({
  host: '127.0.0.1',
  port: 0,
  version: '1.20.4',
  'online-mode': false
})

server.on('error', error => {
  console.error('SERVER_ERROR', error.stack)
  process.exitCode = 1
})
server.on('listening', () => console.log('LISTEN', server.socketServer.address().port))
let connectionNumber = 0
server.on('playerJoin', client => {
  const connectionId = ++connectionNumber
  client.on('error', error => console.error('CLIENT_ERROR', error.stack))
  client.on('packet', (value, meta) => { if (['position', 'position_look', 'entity_action', 'block_dig', 'chat_message'].includes(meta.name)) console.log('RECEIVED', meta.name, JSON.stringify(value, (_, v) => typeof v === 'bigint' ? String(v) : v)) })
  client.write('login', {
    ...data.loginPacket,
    entityId: 42,
    isHardcore: false,
    gameMode: 0,
    previousGameMode: -1,
    maxPlayers: 10,
    viewDistance: 4,
    simulationDistance: 4,
    hashedSeed: [0, 0]
  })
  client.write('position', { x: 0, y: 65, z: 0, yaw: 0, pitch: 0, flags: 0, teleportId: 1 })
  let interactionSeen = false
  client.on('use_entity', () => { interactionSeen = true })
  let sneakStarted = false
  let spoofedAction = false
  client.on('entity_action', action => {
    if (action.entityId !== 42) {
      spoofedAction = true
      return
    }
    if (action.actionId === 'start_sneaking') sneakStarted = true
    if (sneakStarted && action.actionId === 'stop_sneaking') {
      client.write('system_chat', { content: nbt.comp({ text: nbt.string('sneak-ok') }), isActionBar: false })
      console.log('SNEAK_OK', client.username)
    }
  })
  let digStarted = false
  let digFinished = false
  client.on('block_dig', dig => {
    if (dig.location.x !== 1 || dig.location.y !== 64 || dig.location.z !== 2 || dig.face !== 5) return
    if (dig.status === 0) digStarted = true
    if (digStarted && dig.status === 2) {
      digFinished = true
      client.write('system_chat', { content: nbt.comp({ text: nbt.string('dig-ok') }), isActionBar: false })
      console.log('DIG_OK', client.username)
    }
  })
  client.on('chat_message', message => {
    if (message.message === 'hello modern') {
      client.write('system_chat', { content: nbt.comp({ text: nbt.string('chat-ok') }), isActionBar: false })
      console.log('CHAT_OK', client.username)
    } else if (message.message === 'sneak barrier') {
      client.write('system_chat', { content: nbt.comp({ text: nbt.string(spoofedAction ? 'sneak-failed' : 'sneak-safe') }), isActionBar: false })
    } else if (message.message === 'interaction barrier') {
      client.write('system_chat', { content: nbt.comp({ text: nbt.string(interactionSeen ? 'interaction-failed' : 'interaction-safe') }), isActionBar: false })
    } else if (message.message === 'dig barrier') {
      client.write('system_chat', { content: nbt.comp({ text: nbt.string(digStarted && !digFinished ? 'dig-safe' : 'dig-failed') }), isActionBar: false })
    } else if (message.message === 'world please') {
      // 24 all-air sections covering the 1.20.4 overworld (-64..319).
      // Each contains a singleton air palette and a singleton plains biome.
      const section = Buffer.from([0, 0, 0, 0, 0, 0, data.biomesByName.plains.id, 0])
      client.write('map_chunk', {
        x: 0, z: 0, heightmaps: nbt.comp({}), chunkData: Buffer.concat(Array(24).fill(section)),
        blockEntities: [], skyLightMask: [], blockLightMask: [], emptySkyLightMask: [], emptyBlockLightMask: [],
        skyLight: [], blockLight: []
      })
      client.write('block_change', { location: { x: 1, y: 64, z: 2 }, type: data.blocksByName.stone.defaultState })
      console.log('WORLD_SENT', client.username)
    } else if (message.message === 'stress world') {
      const section = Buffer.from([0, 0, 0, 0, 0, 0, data.biomesByName.plains.id, 0])
      const chunkData = Buffer.concat(Array(24).fill(section))
      for (let x = 0; x < 16; x++) {
        client.write('map_chunk', {
          x, z: 0, heightmaps: nbt.comp({}), chunkData,
          blockEntities: [], skyLightMask: [], blockLightMask: [], emptySkyLightMask: [], emptyBlockLightMask: [],
          skyLight: [], blockLight: []
        })
      }
      // No REMOVE_PLAYER follows: disconnect must release this entire tab list.
      const players = Array.from({ length: 64 }, (_, index) => ({
        uuid: `12345678-1234-4000-8000-${(connectionId * 64 + index).toString(16).padStart(12, '0')}`,
        player: { name: `Stress${index}`, properties: [] }
      }))
      client.write('player_info', { action: { add_player: true }, data: players })
      client.write('system_chat', { content: nbt.comp({ text: nbt.string('players-ok') }), isActionBar: false })
    } else if (message.message === 'multi please') {
      // Two 1.20.4 block states in section y=4. The first is a door, which
      // exposed a phantom air entry in the upstream Beta translator.
      client.write('multi_block_change', {
        chunkCoordinates: { x: 0, y: 4, z: 0 },
        records: [
          (data.blocksByName.oak_door.defaultState << 12) | (2 << 8) | (2 << 4),
          (data.blocksByName.stone.defaultState << 12) | (3 << 8) | (2 << 4)
        ]
      })
      client.write('system_chat', { content: nbt.comp({ text: nbt.string('multi-ok') }), isActionBar: false })
    } else if (message.message === 'high please') {
      for (const y of [-1, 128, 200, 256]) {
        client.write('block_change', { location: { x: 1, y, z: 2 }, type: data.blocksByName.oak_door.defaultState })
      }
      client.write('system_chat', { content: nbt.comp({ text: nbt.string('high-ok') }), isActionBar: false })
    }
  })
  let sentChat = false
  client.on('position', position => {
    if (!sentChat && position.x === 12.5 && position.y === 71 && position.z === -3 && position.onGround) {
      sentChat = true
      client.write('system_chat', { content: nbt.comp({ text: nbt.string('Привет, чай!') }), isActionBar: false })
      console.log('MOVEMENT_OK', client.username)
    }
  })
})
